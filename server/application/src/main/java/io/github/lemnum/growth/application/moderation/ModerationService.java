package io.github.lemnum.growth.application.moderation;

import io.github.lemnum.growth.application.admin.AdminAuditService;
import io.github.lemnum.growth.application.auth.AccessPolicy;
import io.github.lemnum.growth.application.error.BizException;
import io.github.lemnum.growth.application.model.Views.ModerationDecision;
import io.github.lemnum.growth.application.model.Views.ModerationDetail;
import io.github.lemnum.growth.application.model.Views.ModerationItem;
import io.github.lemnum.growth.application.model.Views.ModerationPage;
import io.github.lemnum.growth.application.port.FileStore;
import io.github.lemnum.growth.application.port.ModerationStore;
import java.time.Clock;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 人工审核：待审队列、详情、一键通过/拒绝。
 *
 * <p><b>为什么是独立的一个域</b>：审核员不是任何家庭的成员。走 {@code DiaryService.detail}
 * 会在第一行 {@code requireMember} 就被拦成 4004，而给他开一个"跨家庭读日记"的后门，
 * 等于把内容域的可见性规则拆掉一半。这里自带一套只读队列 SQL，条件比内容域更严
 * （必须"未人工审 + 未删 + 机器未通过"），查不到就是 404——靠 ID 遍历也看不到别人家正常日记。
 *
 * <p><b>鉴权只有一行</b>：{@code access.require(userId, "diary.audit.manual")}。
 * 管理员靠 {@code is_super} 在第一步放行，审核员靠 {@code sys_role_permission} 挂着的那条权限放行，
 * 其余人 403/3021。这里没有任何角色码常量——"谁是审核员"是数据，不是代码。
 *
 * <p><b>人工结论独立成列，绝不覆写 {@code audit_status}</b>：机器字段是证据链，
 * 而且 {@code refreshAudit} 会按三段机器状态重算总状态，写进去的结果迟早被冲掉。
 * 可见性用 OR 把两条轴并起来（见 {@code DiaryMapper.diaryVisible}），
 * 这才是"人工通过可以无视机器结论"的准确落点。
 */
@Service
public class ModerationService {

    private static final Logger log = LoggerFactory.getLogger(ModerationService.class);

    /** 这个权限点是本域唯一的口令，写常量是为了不让字符串散落在四个方法里。 */
    private static final String PERM_MANUAL_AUDIT = "diary.audit.manual";

    private static final String STATUS_NONE = "none";
    private static final String STATUS_PASS = "pass";
    private static final String STATUS_REJECT = "reject";
    /** 机器轴里"还没出结论"的取值，工作台的"待审"tab 就是它。 */
    private static final String MACHINE_AUDITING = "auditing";

    private static final int DEFAULT_LIMIT = 20;
    private static final int MAX_LIMIT = 50;
    private static final int REASON_MAX = 200;

    private final ModerationStore store;
    private final FileStore files;
    private final AccessPolicy access;
    private final AdminAuditService audit;
    private final Clock clock;

    public ModerationService(ModerationStore store, FileStore files, AccessPolicy access,
                             AdminAuditService audit, Clock clock) {
        this.store = store;
        this.files = files;
        this.access = access;
        this.audit = audit;
        this.clock = clock;
    }

    /**
     * 待审列表。
     *
     * @param status {@code all}（默认）/ {@code rejected} / {@code pending}
     */
    public ModerationPage list(long auditorId, String status, Long cursorTime, Long cursorId, int limit) {
        access.require(auditorId, PERM_MANUAL_AUDIT);
        String machineStatus = normalizeStatusFilter(status);
        int size = limit <= 0 ? DEFAULT_LIMIT : Math.min(MAX_LIMIT, limit);

        // 多取一条判 hasMore：再数一次「剩余多少」是另一条 SQL，而前端只需要知道"还有没有"
        List<ModerationItem> rows = store.page(machineStatus, cursorTime, cursorId, size + 1);
        boolean hasMore = rows.size() > size;
        List<ModerationItem> items = hasMore ? List.copyOf(rows.subList(0, size)) : rows;
        return new ModerationPage(items, hasMore, store.count(machineStatus));
    }

    /** 待审详情。规则同列表，多给一组图。 */
    public ModerationDetail detail(long auditorId, long diaryId) {
        access.require(auditorId, PERM_MANUAL_AUDIT);
        ModerationItem item = store.find(diaryId)
                .orElseThrow(() -> BizException.notFound(4006, "这条日记不在待审列表中"));
        return new ModerationDetail(item, files.listImages(diaryId));
    }

    /**
     * 一键通过 / 拒绝。
     *
     * <p>pass 直接生效：不做二次确认——"一键"就是字面意思，而且人工通过不改变内容，
     * 误点的后果是"本该被拦的日记被放行"，由审核员自己收敛（撤销走"作者编辑→重审"）。
     *
     * <p>reject 必须填理由：理由落库供作者在详情里自看。<b>不推送通知</b>（本产品没有通知通道），
     * 所以理由要写得能独立看懂——它没有上下文，作者只能看到这一句话。
     */
    @Transactional
    public ModerationDecision decide(long auditorId, long diaryId, String decision, String reason) {
        access.require(auditorId, PERM_MANUAL_AUDIT);
        String target = normalizeDecision(decision);
        String cleanReason = normalizeReason(target, reason);
        long now = clock.millis();

        if (!store.decide(diaryId, target, auditorId, cleanReason, now)) {
            // 两种可能都归到这里：别人抢先审了，或机器刚好判过、这条已经出队
            throw BizException.conflict(5018, "这条日记已不在待审列表中，请刷新");
        }

        // 审计写在业务事务内：改了却查不到，比没有审计更糟
        audit.record(auditorId, AdminAuditService.TARGET_DIARY, diaryId,
                "diary.manual_audit." + target,
                "{\"manualAuditStatus\":\"" + STATUS_NONE + "\"}",
                "{\"manualAuditStatus\":\"" + target + "\",\"by\":" + auditorId + "}");
        log.info("人工审核 diaryId={} decision={} auditor={}", diaryId, target, auditorId);

        return new ModerationDecision(diaryId, target, auditorId, now);
    }

    // ------------------------------------------------------------------ 内部

    /**
     * tab → 机器状态条件。
     *
     * <p>认不出的值一律当 {@code all} 而不是报错：它是筛选器，不是业务输入；
     * 报错只会让一个手抖的查询参数变成一屏红色。
     */
    private static String normalizeStatusFilter(String status) {
        if (status == null || status.isBlank()) {
            return null;
        }
        String st = status.trim().toLowerCase();
        if ("rejected".equals(st)) {
            return STATUS_REJECT;
        }
        if ("pending".equals(st)) {
            return MACHINE_AUDITING;
        }
        return null;
    }

    private static String normalizeDecision(String decision) {
        String value = decision == null ? "" : decision.trim().toLowerCase();
        if (!STATUS_PASS.equals(value) && !STATUS_REJECT.equals(value)) {
            throw BizException.badRequest(1039, "审核结论只能是 pass 或 reject");
        }
        return value;
    }

    /** 通过不需要理由；拒绝必须有，且不能超长（理由要作为一句话展示给作者）。 */
    private static String normalizeReason(String target, String reason) {
        String raw = reason == null ? "" : reason.trim();
        if (STATUS_PASS.equals(target)) {
            return null;
        }
        if (raw.isEmpty()) {
            throw BizException.badRequest(1050, "拒绝理由不能为空");
        }
        if (raw.length() > REASON_MAX) {
            throw BizException.badRequest(1050, "拒绝理由最多 " + REASON_MAX + " 个字");
        }
        return raw;
    }
}
