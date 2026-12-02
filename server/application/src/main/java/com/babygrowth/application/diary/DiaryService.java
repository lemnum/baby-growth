package com.babygrowth.application.diary;

import com.babygrowth.application.error.BizException;
import com.babygrowth.application.family.FamilyService;
import com.babygrowth.application.model.Views.ChildView;
import com.babygrowth.application.model.Views.DiaryCard;
import com.babygrowth.application.model.Views.DiaryRow;
import com.babygrowth.application.model.Views.DiaryView;
import com.babygrowth.application.model.Views.FileAssetView;
import com.babygrowth.application.model.Views.ImageRef;
import com.babygrowth.application.model.Views.MemberView;
import com.babygrowth.application.port.AuditPort;
import com.babygrowth.application.port.DiaryStore;
import com.babygrowth.application.port.FileStore;
import com.babygrowth.application.port.IdempotencyStore;
import java.time.Clock;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 成长日记用例：发布、详情、编辑、删除、时间轴。
 *
 * <p>四条不能动的规则：
 * <ol>
 *   <li>{@code family_id} 由 {@code child.family_id} 推导，绝不接受前端各传一个（否则能把日记发到别人家孩子名下）</li>
 *   <li>日记不对外：所有读取都先过家庭成员校验，URL 里出现 diary_id 也要再校验一次</li>
 *   <li>发布必须幂等：同一个 {@code requestId} 只出一条日记（弱网连点是真实场景，不是理论问题）</li>
 *   <li><b>审核调用必须在事务外</b>：真实实现是 HTTP 往返，SQLite 单写者，塞进事务会把整库锁住（07 §0.3）</li>
 * </ol>
 *
 * <p><b>为什么发布不用 {@code @Transactional} 而用 {@link TransactionTemplate}</b>：
 * 幂等要做"先查 → 事务内写 → 撞唯一键再查"，catch 必须发生在事务边界之外。注解式事务在方法抛异常时
 * 整笔回滚且没有可插入的收尾逻辑，所以这里外层编排、内层编程式事务。
 */
@Service
public class DiaryService {

    private static final Logger log = LoggerFactory.getLogger(DiaryService.class);

    /** 单页上限：前端上拉一屏 10 条足够，硬上限防止 pageSize=999999 扫库。 */
    private static final int MAX_PAGE_SIZE = 50;
    private static final int DEFAULT_PAGE_SIZE = 10;
    private static final int MAX_IMAGES = 9;
    private static final int MAX_TITLE = 60;
    private static final int MAX_TEXT = 2000;

    /** 审核三态。库里的值是 07 §3.3 那张可见性表的键，不能改名。 */
    public static final String AUDIT_PASS = "pass";
    public static final String AUDIT_AUDITING = "auditing";
    public static final String AUDIT_REJECT = "reject";

    /** 幂等键的作用域：唯一键是 (user_id, idem_key)，endpoint 只作记录，不进索引。 */
    private static final String ENDPOINT_POST = "POST:/api/families/{familyId}/diaries";
    private static final long IDEM_TTL_MILLIS = 24 * 3600_000L;
    private static final Pattern REQUEST_ID = Pattern.compile("^[A-Za-z0-9_-]{8,64}$");

    private final DiaryStore diaries;
    private final FileStore files;
    private final IdempotencyStore idempotency;
    private final FamilyService familyService;
    private final AuditPort audit;
    private final TransactionTemplate tx;
    private final Clock clock;

    public DiaryService(DiaryStore diaries, FileStore files, IdempotencyStore idempotency,
                        FamilyService familyService, AuditPort audit, TransactionTemplate tx, Clock clock) {
        this.diaries = diaries;
        this.files = files;
        this.idempotency = idempotency;
        this.familyService = familyService;
        this.audit = audit;
        this.tx = tx;
        this.clock = clock;
    }

    /** 发布结果：客户端要按 {@code auditStatus} 决定"回时间轴"还是"提示审核中"。 */
    public record PostResult(long diaryId, String auditStatus) {
    }

    /**
     * 发布日记（幂等）。
     *
     * <p>{@code postTime} 允许早于当前时间（补录），为空则取当前时间。
     * 业务时间与创建时间分两列存，混用会让补录彻底打乱时间线。
     *
     * @param fileIds   已经上传拿到的图片 ID，顺序即展示顺序。空表示纯文字
     * @param requestId 客户端生成的幂等键；空表示不做幂等保护（仅兼容老客户端）
     * @return 日记 ID + 审核状态；同一 {@code requestId} 重复提交返回首次的 ID 与最新状态
     */
    public PostResult post(long userId, long familyId, long childId, String title, String text,
                           List<Long> fileIds, Long postTime, String requestId) {
        String idemKey = normalizeRequestId(requestId);

        // 快路径：绝大多数重试走这里（用户点"重试"、前端自动重发）。
        // 多读一次是为了拿到真实审核状态——重试时不能假装"已通过"。
        if (idemKey != null) {
            Optional<Long> done = findIdempotent(userId, idemKey);
            if (done.isPresent()) {
                return replay(userId, familyId, done.get());
            }
        }

        try {
            Long diaryId = tx.execute(status -> doPost(userId, familyId, childId, title, text,
                    fileIds, postTime, idemKey));
            return auditAndFinish(diaryId == null ? 0L : diaryId, trimToNull(title), trimToNull(text));
        } catch (DuplicateRequestException ex) {
            // 事务已回滚（那条重复的日记没落库）。回查拿到并发请求写入的结果直接返回，
            // 前端仍然只看到一个 diaryId；查不到说明对方还在处理，让它稍后重试。
            Optional<Long> done = findIdempotent(userId, ex.requestId);
            if (done.isPresent()) {
                log.info("重复提交命中唯一键，返回首次结果 userId={} requestId={} diaryId={}",
                        userId, ex.requestId, done.get());
                return replay(userId, familyId, done.get());
            }
            throw BizException.conflict(5002, "请求正在处理，请稍后再试");
        }
    }

    /**
     * 事务内逻辑：鉴权 → 校验 → 写日记（auditing）→ 绑定图片 → 记幂等键（最后一条，撞键即整笔回滚）。
     *
     * <p>绑定放最后一步之前而不是发布之后：绑不上（图被别人抢走/不是自己传的）必须让整条日记回滚。
     * 留一条 {@code image_count=2} 但 {@code diary_image} 只有 1 行的记录，详情页会永远少一张图，
     * 而且没有任何入口能修。
     */
    private long doPost(long userId, long familyId, long childId, String title, String text,
                        List<Long> fileIds, Long postTime, String idemKey) {
        MemberView member = familyService.requireMember(familyId, userId, true);
        ChildView child = familyService.requireChild(familyId, childId);
        if (!familyService.switchAllows(familyId, member, "diary.post")) {
            throw BizException.forbidden(3007, "创建者已关闭发日记权限");
        }

        String normalizedTitle = trimToNull(title);
        String normalizedText = trimToNull(text);
        List<Long> images = normalizeFileIds(fileIds);
        if (normalizedTitle == null && normalizedText == null && images.isEmpty()) {
            throw BizException.badRequest(1008, "标题、正文、图片至少填一项");
        }
        if (normalizedTitle != null && normalizedTitle.length() > MAX_TITLE) {
            throw BizException.badRequest(1009, "标题最多 " + MAX_TITLE + " 个字");
        }
        if (normalizedText != null && normalizedText.length() > MAX_TEXT) {
            throw BizException.badRequest(1010, "正文最多 " + MAX_TEXT + " 个字");
        }

        long now = clock.millis();
        long effectivePostTime = postTime == null || postTime <= 0 ? now : postTime;
        if (effectivePostTime > now) {
            throw BizException.badRequest(1012, "发布时间不能晚于当前时间");
        }

        // 先落 auditing：审核在事务外做（网络 IO 不能进事务），回来再回填 pass/reject。
        // 这样即使进程在审核途中被杀死，记录也停在"待审"而不是"已通过"——宁可不可见，不可误放。
        long diaryId = diaries.createDiary(child.familyId(), child.id(), member.id(), userId,
                normalizedTitle, normalizedText, images.size(), effectivePostTime, AUDIT_AUDITING, now);

        for (int i = 0; i < images.size(); i++) {
            bindImage(userId, familyId, diaryId, images.get(i), i);
        }

        if (idemKey != null) {
            // 放最后：撞唯一索引时前面写的 diary 随事务回滚，不会留下孤儿日记
            boolean saved = idempotency.saveResult(userId, idemKey, ENDPOINT_POST,
                    Long.toString(diaryId), now, now + IDEM_TTL_MILLIS);
            if (!saved) {
                throw new DuplicateRequestException(idemKey);
            }
        }
        return diaryId;
    }

    /**
     * 认领一张图：CAS 绑定 → 冗余宽高写 {@code diary_image}。
     *
     * <p>宽高从 {@code file_asset} 复制过来，不重复探测：探测过的值就那一份，
     * 两处各算一次迟早会对不上（尤其 WebP 这种"有时读得出有时读不出"的格式）。
     */
    private void bindImage(long userId, long familyId, long diaryId, long fileId, int sortNo) {
        if (!files.bindToDiary(fileId, diaryId, familyId, userId)) {
            // 四种原因合并成一句：不存在 / 不是本家庭的 / 不是我上传的 / 已被别的日记抢走。
            // 分开报会把"这个 fileId 存在"的信息漏给不该知道的人
            throw BizException.badRequest(1017, "图片无效或已被使用，请重新选择");
        }
        FileAssetView asset = files.findAsset(fileId)
                .orElseThrow(() -> BizException.badRequest(1017, "图片无效或已被使用，请重新选择"));
        files.insertDiaryImage(diaryId, fileId, sortNo, asset.width(), asset.height());
    }

    /**
     * 事务外审核并回填。
     *
     * <p>三种落法：
     * <ul>
     *   <li>通过 → 回填 pass，返回 200</li>
     *   <li>驳回 → 回填 reject 后抛 1014。<b>记录保留</b>，作者在时间轴里能看到并改写重提</li>
     *   <li>超时 → 保持 auditing，返回 200 带 {@code auditStatus=auditing}，家人看不到</li>
     * </ul>
     */
    private PostResult auditAndFinish(long diaryId, String title, String text) {
        AuditPort.Result result = audit.judge(title, text);
        if (result.verdict() == AuditPort.Verdict.PENDING) {
            log.info("审核未出结果，保持待审 diaryId={}", diaryId);
            return new PostResult(diaryId, AUDIT_AUDITING);
        }
        String status = result.passed() ? AUDIT_PASS : AUDIT_REJECT;
        if (!diaries.markAudit(diaryId, status, result.reason(), clock.millis())) {
            // 只在并发编辑/删除抢在前面时发生：以库里的状态为准，不覆盖
            log.warn("回填审核结果失败（状态已变） diaryId={} 目标状态={}", diaryId, status);
        }
        if (!result.passed()) {
            throw BizException.badRequest(1014, result.reason() == null ? "内容未通过审核，请修改后重试" : result.reason());
        }
        return new PostResult(diaryId, AUDIT_PASS);
    }

    /** 幂等命中时重放首次结果：状态取库里最新的，不能假设"上次是通过的"。 */
    private PostResult replay(long userId, long familyId, long diaryId) {
        Optional<DiaryRow> row = diaries.findRow(familyId, diaryId, userId);
        if (row.isEmpty()) {
            // 首条已被作者删掉（或状态不再可见）。仍返回同一个 id：幂等只保证"不再新建一条"
            return new PostResult(diaryId, "deleted");
        }
        DiaryRow current = row.get();
        if (AUDIT_REJECT.equals(current.auditStatus())) {
            throw BizException.badRequest(1014, current.auditRejectReason() == null
                    ? "内容未通过审核，请修改后重试" : current.auditRejectReason());
        }
        return new PostResult(diaryId, current.auditStatus());
    }

    /**
     * 日记详情。
     *
     * <p>读操作不要求家庭 {@code writable}：冷静期（frozen）里成员仍要能看到已有内容（07 §2.2）。
     */
    public DiaryView detail(long userId, long familyId, long diaryId) {
        MemberView member = familyService.requireMember(familyId, userId, false);
        DiaryRow row = diaries.findRow(familyId, diaryId, userId)
                .orElseThrow(() -> BizException.notFound(4006, "日记不存在或已删除"));
        return DiaryView.of(row, userId, canEdit(row, member, userId), canDelete(row, member, userId),
                files.listImages(diaryId));
    }

    /**
     * 编辑：只允许改标题与正文，图片与顺序不可变（03 §5）。
     *
     * <p><b>只有作者本人能编辑，家庭创建者也不行</b>：删别人的记录是管理行为，
     * 改别人的措辞是改写事实，两者不是一回事。
     *
     * <p>改完重新送审：{@code audit_status} 打回 {@code auditing}，期间家人看不到新内容。
     */
    public DiaryView update(long userId, long familyId, long diaryId, String title, String content) {
        familyService.requireMember(familyId, userId, true);
        DiaryRow row = diaries.findRow(familyId, diaryId, userId)
                .orElseThrow(() -> BizException.notFound(4006, "日记不存在或已删除"));
        if (row.authorUserId() != userId) {
            throw BizException.forbidden(3007, "只有作者本人可以编辑这条记录");
        }
        if (AUDIT_AUDITING.equals(row.auditStatus())) {
            // 审核中改写会让结果对不上：先等这一轮出结果，前端提示"审核中"而不是让人干等
            throw BizException.conflict(5003, "这条记录正在审核，请稍后再试");
        }

        String normalizedTitle = trimToNull(title);
        String normalizedText = trimToNull(content);
        if (normalizedTitle == null && normalizedText == null && row.imageCount() == 0) {
            throw BizException.badRequest(1008, "标题、正文、图片至少填一项");
        }
        if (normalizedTitle != null && normalizedTitle.length() > MAX_TITLE) {
            throw BizException.badRequest(1009, "标题最多 " + MAX_TITLE + " 个字");
        }
        if (normalizedText != null && normalizedText.length() > MAX_TEXT) {
            throw BizException.badRequest(1010, "正文最多 " + MAX_TEXT + " 个字");
        }

        long now = clock.millis();
        // 单条 UPDATE 自带原子性，不再外套事务；审核调用必须留在事务外
        if (!diaries.updateContent(familyId, diaryId, normalizedTitle, normalizedText, AUDIT_AUDITING, now)) {
            throw BizException.notFound(4006, "日记不存在或已删除");
        }

        AuditPort.Result result = audit.judge(normalizedTitle, normalizedText);
        if (result.verdict() != AuditPort.Verdict.PENDING) {
            String status = result.passed() ? AUDIT_PASS : AUDIT_REJECT;
            if (!diaries.markAudit(diaryId, status, result.reason(), clock.millis())) {
                log.warn("编辑后回填审核结果失败（状态已变） diaryId={}", diaryId);
            }
            if (!result.passed()) {
                throw BizException.badRequest(1014, result.reason() == null
                        ? "内容未通过审核，请修改后重试" : result.reason());
            }
        }
        // 返回最新状态：通过时别人已可见，审核中/驳回时只有自己看得到（前端据此显示角标）
        return detail(userId, familyId, diaryId);
    }

    /**
     * 删除（逻辑删除，{@code deleted_seq = id}）。
     *
     * <p>本期不做回收站：没有"最近删除"列表，也没有 {@code restore}，所以删了就是删了。
     * 恢复接口等到回收站一起做，否则是个点了没处找的死入口。
     *
     * <p><b>不动图片</b>：日记行还在（逻辑删除），图片也留在 {@code normal}——提前回收会让
     * 将来恢复出来的日记缺图。这些图不会被孤儿清理误伤，因为 {@code biz_id} 非空。
     */
    public void delete(long userId, long familyId, long diaryId) {
        MemberView member = familyService.requireMember(familyId, userId, true);
        DiaryRow row = diaries.findRow(familyId, diaryId, userId)
                .orElseThrow(() -> BizException.notFound(4006, "日记不存在或已删除"));
        if (!canDelete(row, member, userId)) {
            throw BizException.forbidden(3007, "没有删除这条记录的权限");
        }
        if (!diaries.softDelete(familyId, diaryId, userId, clock.millis())) {
            // CAS 失败：另一个请求刚删掉了
            throw BizException.notFound(4006, "日记不存在或已删除");
        }
    }

    /**
     * 时间轴分页（游标，不用 OFFSET）。
     *
     * <p>{@code cursorTime}/{@code cursorId} 为 null 取第一页；返回不足 limit 条表示到底了。
     */
    public List<DiaryCard> timeline(long userId, long familyId, long childId,
                                    Long cursorTime, Long cursorId, Integer limit) {
        familyService.requireMember(familyId, userId, false);
        familyService.requireChild(familyId, childId);

        int size = limit == null || limit <= 0 ? DEFAULT_PAGE_SIZE : Math.min(limit, MAX_PAGE_SIZE);
        return diaries.pageTimeline(childId, userId, cursorTime, cursorId, size);
    }

    /**
     * 能编辑 = 本人 + 不在审核中 + 家庭可写。
     *
     * <p>驳回的可以改——这正是"驳回后重提"的入口，不能顺手关掉。
     * 冻结家庭（frozen）只读：写接口会 3012，这里提前把按钮关掉，别让用户点了才被告知。
     */
    private static boolean canEdit(DiaryRow row, MemberView member, long userId) {
        return member.active() && row.authorUserId() == userId
                && !AUDIT_AUDITING.equals(row.auditStatus());
    }

    /** 能删除 = 家庭可写 + （本人走 {@code diary.delete.own} 开关，或创建者直接过，07 §2.3）。 */
    private boolean canDelete(DiaryRow row, MemberView member, long userId) {
        if (!member.active()) {
            return false;
        }
        if (member.owner()) {
            return true;
        }
        return row.authorUserId() == userId
                && familyService.switchAllows(row.familyId(), member, "diary.delete.own");
    }

    /** 事务内用来"主动回滚"的信号：同一个 requestId 在这笔提交之前已被写入。 */
    private static final class DuplicateRequestException extends RuntimeException {

        private final transient String requestId;

        DuplicateRequestException(String requestId) {
            super("duplicate requestId: " + requestId, null, false, false);
            this.requestId = requestId;
        }
    }

    /**
     * 校验图片 ID 列表。
     *
     * <p>重复 ID 单独报 1018 而不是让它撞 {@code ux_image_file}：撞唯一索引会翻成
     * "未预期异常"，前端只能看到 9000，排查时还得去翻日志才知道是前端把图传重了。
     */
    private static List<Long> normalizeFileIds(List<Long> fileIds) {
        if (fileIds == null || fileIds.isEmpty()) {
            return List.of();
        }
        if (fileIds.size() > MAX_IMAGES) {
            throw BizException.badRequest(1011, "最多上传 " + MAX_IMAGES + " 张图片");
        }
        Set<Long> seen = new HashSet<>(fileIds.size());
        List<Long> result = new ArrayList<>(fileIds.size());
        for (Long fileId : fileIds) {
            if (fileId == null || fileId <= 0) {
                throw BizException.badRequest(1000, "图片参数不合法");
            }
            if (!seen.add(fileId)) {
                throw BizException.badRequest(1018, "同一张图片不能重复添加");
            }
            result.add(fileId);
        }
        return result;
    }

    /** 空/空白视为"没传"（不做幂等）；格式非法直接 400，不要静默降级。 */
    private static String normalizeRequestId(String requestId) {
        if (requestId == null || requestId.isBlank()) {
            return null;
        }
        String value = requestId.trim();
        if (!REQUEST_ID.matcher(value).matches()) {
            throw BizException.badRequest(1013, "requestId 需为 8-64 位字母、数字、下划线或横线");
        }
        return value;
    }

    private Optional<Long> findIdempotent(long userId, String idemKey) {
        return idempotency.findResult(userId, idemKey, clock.millis())
                .flatMap(DiaryService::parseDiaryId);
    }

    private static Optional<Long> parseDiaryId(String result) {
        try {
            return Optional.of(Long.parseLong(result.trim()));
        } catch (NumberFormatException ex) {
            log.warn("幂等记录的结果不是 diaryId：{}", result);
            return Optional.empty();
        }
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
