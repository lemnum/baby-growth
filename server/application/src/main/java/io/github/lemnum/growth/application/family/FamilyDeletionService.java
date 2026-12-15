package io.github.lemnum.growth.application.family;

import io.github.lemnum.growth.application.error.BizException;
import io.github.lemnum.growth.application.model.Views.FamilyDeletionView;
import io.github.lemnum.growth.application.model.Views.FamilyLifecycle;
import io.github.lemnum.growth.application.model.Views.MemberRow;
import io.github.lemnum.growth.application.model.Views.MemberView;
import io.github.lemnum.growth.application.port.FamilyDeletionStore;
import io.github.lemnum.growth.application.port.FamilyStore;
import io.github.lemnum.growth.application.port.SystemConfigPort;
import java.time.Clock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 家庭三段式删除 + 创建者转让（02 §1 · S10 / S11、07 §7.2 / §7.3）。
 *
 * <p>八条规则决定了这里的写法：
 *
 * <ol>
 *   <li><b>删除不是一个动作</b>：申请 → 7 天只读冷静期 → 二次确认 → 后台遍历。
 *       第一下点击就必须让"数据还在"，否则冷静期只是一句文案（02 §1）。</li>
 *   <li><b>冷静期时长在申请时快照写入</b> {@code purge_available_at}，不在查询时现算。
 *       现算的话，管理员把 7 天改成 3 天会让一批已冻结的家庭瞬间满足删除条件。</li>
 *   <li><b>「满 7 天」的唯一实现点是那条 CAS</b>（{@code status='frozen' AND purge_available_at <= now}），
 *       不能只在 UI 上禁用按钮——UI 只是提示，接口才是约束。</li>
 *   <li><b>撤销随时可以</b>，满了 7 天也行。数据保护优先于流程严格。</li>
 *   <li><b>空家庭跳过冷静期</b>：没日记、没档案、没别人，没有数据可保护，等 7 天只是折磨。</li>
 *   <li><b>二次确认的同步部分必须短</b>：只改状态 + 移成员 + 撤销邀请，
 *       真正的数据遍历交给后台。一个几万行的事务会卡死 SQLite 的其他写请求。</li>
 *   <li><b>冻结期间转让被禁止</b>：想转让就先撤销删除。否则会出现"新 owner 接下了一个
 *       已被申请删除的家庭"，他既不知道也拦不住。</li>
 *   <li><b>创建者不能被移除、不能退出</b>，只能转让或删除——所以这里也是他唯一的出口。</li>
 * </ol>
 */
@Service
public class FamilyDeletionService {

    private static final Logger log = LoggerFactory.getLogger(FamilyDeletionService.class);

    private static final long DAY_MILLIS = 24 * 3600_000L;

    /** 冷静期配置的下限。配得比 7 天短，冷静期的意义就没了（02 §1 · S11）。 */
    private static final int MIN_DELAY_DAYS = 7;
    private static final int MAX_DELAY_DAYS = 30;

    private final FamilyStore families;
    private final FamilyDeletionStore deletions;
    private final FamilyService familyService;
    private final SystemConfigPort config;
    private final Clock clock;

    public FamilyDeletionService(FamilyStore families, FamilyDeletionStore deletions,
                                 FamilyService familyService, SystemConfigPort config, Clock clock) {
        this.families = families;
        this.deletions = deletions;
        this.familyService = familyService;
        this.config = config;
        this.clock = clock;
    }

    // ------------------------------------------------------------------ 查询

    /**
     * 当前家庭的删除状态。任何成员都能看（冷静期横幅对全家可见，不是只给创建者看）。
     *
     * <p>{@code writable=false}：frozen 的家庭也要能查这个，否则滚动到横幅都没数据。
     * 非成员仍然是 404，不区分"家庭不存在"与"你不在里面"。
     */
    public FamilyDeletionView deletionState(long userId, long familyId) {
        familyService.requireMember(familyId, userId, false);
        FamilyLifecycle lifecycle = requireLifecycle(familyId);
        return FamilyDeletionView.of(lifecycle, deletions.isEmptyFamily(familyId), clock.millis());
    }

    // ------------------------------------------------------------------ 转让创建者

    /**
     * 转让创建者：仅创建者可发起，目标必须是 {@code parent} 的 active 成员。
     *
     * <p>为什么不能转给 kid：小孩账号绑的是宝宝档案，让他当 owner 等于把"谁能删家庭"
     * 交给一个可能只有几岁的账号（02 §1 · S10）。所以 kid 是 {@code 3011} 而不是"试一试"。
     *
     * <p>{@code writable=true}：冷静期里禁止转让。想转让就先撤销删除——这条不是流程洁癖：
     * 把家庭转给一个不知情的人，而它 3 天后就会被删，比直接拒绝恶劣得多。
     */
    @Transactional
    public void transferOwnership(long userId, long familyId, long targetMemberId) {
        MemberView me = familyService.requireMember(familyId, userId, true);
        if (!me.owner()) {
            throw BizException.forbidden(3007, "只有家庭创建者可以转让");
        }
        if (targetMemberId == me.id()) {
            throw BizException.badRequest(1023, "不能转让给自己");
        }

        MemberRow target = families.listMembers(familyId).stream()
                .filter(row -> row.memberId() == targetMemberId)
                .findFirst()
                // 查不到统一 404：可能是已离开的成员，也可能是不存在的 id，都不该区分
                .orElseThrow(() -> BizException.notFound(4008, "成员不存在或已离开该家庭"));
        if (target.isOwner()) {
            // 走到这里说明前端把当前 owner 自己传进来了，和"转给自己"同义
            throw BizException.badRequest(1023, "不能转让给自己");
        }
        if (!"parent".equals(target.role())) {
            throw BizException.forbidden(3011, "只能转让给家长，不能转给亲友或小孩");
        }

        // 一步 CAS：只改 owner_member_id。原来"先降后升"两步是为了绕开 role 上的部分唯一索引，
        // owner 移出 role 之后不再需要，5009 那种"降了但没升上"的中间态也从结构上消失。
        if (!families.transferOwner(familyId, me.id(), targetMemberId, clock.millis())) {
            throw BizException.conflict(5009, "家庭状态已变更，请刷新后重试");
        }
        log.info("转让创建者 familyId={} from={} to={} targetUserId={}",
                familyId, userId, targetMemberId, target.userId());
    }

    // ------------------------------------------------------------------ 申请删除

    /**
     * 申请删除：{@code active → frozen}，进入 7 天冷静期。
     *
     * <p><b>要求输入家庭名完全一致</b>：这是防误触的最后一道。用户点错一次不该只靠"再点一次
     * 确认"来兜——输入名字这个动作足够慢，慢到能让人反应过来自己在做什么。
     *
     * @param confirmName 用户输入的家庭名，必须与当前家庭名完全一致（去首尾空白后比）
     */
    @Transactional
    public FamilyDeletionView requestDelete(long userId, long familyId, String confirmName) {
        // writable=false 而不是 true：家庭已 frozen 时 writable=true 会先抛 3012
        // 「仅可查看」，而这里更该说"你已经申请过了"。状态判断在下面自己做，也给得更准。
        MemberView me = familyService.requireMember(familyId, userId, false);
        if (!me.owner()) {
            throw BizException.forbidden(3007, "只有家庭创建者可以删除家庭");
        }
        FamilyLifecycle lifecycle = requireLifecycle(familyId);
        if (lifecycle.frozen()) {
            // 重复申请不该刷新冷静期：那会让"再点一次"变成"延长 7 天"，用户永远删不掉
            throw BizException.conflict(5009, "该家庭已申请删除，请勿重复操作");
        }
        if (!"active".equals(lifecycle.status())) {
            throw BizException.conflict(5009, "家庭状态已变更，请刷新后重试");
        }

        String typed = confirmName == null ? "" : confirmName.trim();
        if (!typed.equals(lifecycle.name())) {
            throw BizException.badRequest(1022, "家庭名称不一致，请输入「" + lifecycle.name() + "」以确认");
        }

        long now = clock.millis();
        boolean empty = deletions.isEmptyFamily(familyId);
        // 空家庭 purge_available_at = now：申请完立刻就能确认，不必等 7 天
        long availableAt = empty ? now : now + delayDays() * DAY_MILLIS;

        if (!deletions.freeze(familyId, now, availableAt, userId)) {
            throw BizException.conflict(5009, "家庭状态已变更，请刷新后重试");
        }
        int revoked = deletions.revokePendingInvites(familyId);
        log.info("家庭申请删除 familyId={} by={} empty={} 冷静期至={} 撤销邀请={}",
                familyId, userId, empty, availableAt, revoked);

        return FamilyDeletionView.of(requireLifecycle(familyId), empty, now);
    }

    // ------------------------------------------------------------------ 撤销

    /**
     * 撤销删除：{@code frozen → active}。
     *
     * <p>不恢复被 revoke 的邀请：撤销删除后"一堆过期邀请突然复活"，比"需要重新邀请一次"
     * 更难解释——用户不记得自己 3 天前发过谁（07 §7.2 b）。
     */
    @Transactional
    public FamilyDeletionView cancelDelete(long userId, long familyId) {
        MemberView me = familyService.requireMember(familyId, userId, false);
        if (!me.owner()) {
            throw BizException.forbidden(3007, "只有家庭创建者可以撤销删除");
        }
        FamilyLifecycle lifecycle = requireLifecycle(familyId);
        if (!lifecycle.frozen()) {
            throw BizException.conflict(5009, "该家庭当前不在冷静期，无需撤销");
        }

        long now = clock.millis();
        if (!deletions.unfreeze(familyId, now)) {
            throw BizException.conflict(5009, "家庭状态已变更，请刷新后重试");
        }
        log.info("家庭撤销删除 familyId={} by={}", familyId, userId);
        return FamilyDeletionView.of(requireLifecycle(familyId), false, now);
    }

    // ------------------------------------------------------------------ 二次确认

    /**
     * 二次确认：{@code frozen → purging}，并把全部成员移出。
     *
     * <p>这里<b>不用</b> {@code writable=true} 的 {@code requireMember}：那个参数在 frozen 家庭
     * 上会直接 3012，而"确认删除"恰恰只能在 frozen 时做。权限判断自己来：先 404（非成员）、
     * 再 403（非创建者）。
     *
     * <p>CAS 失败要分两种：<b>不是 frozen</b>（已被撤销/已被确认）→ 409；
     * <b>未到期</b> → 403 + 剩余秒数，前端据此显示倒计时。
     * 两种都靠"再查一次状态"区分，因为那条 UPDATE 只回答"没改成"。
     */
    @Transactional
    public FamilyDeletionView confirmDelete(long userId, long familyId) {
        MemberView me = familyService.requireMember(familyId, userId, false);
        if (!me.owner()) {
            throw BizException.forbidden(3007, "只有家庭创建者可以删除家庭");
        }
        FamilyLifecycle lifecycle = requireLifecycle(familyId);
        if (lifecycle.purging()) {
            // 幂等：上一次已经确认成功，重复确认不是错误，但也没什么可做的
            return FamilyDeletionView.of(lifecycle, false, clock.millis());
        }
        if (!lifecycle.frozen()) {
            throw BizException.conflict(5009, "该家庭当前不在冷静期");
        }

        long now = clock.millis();
        if (!deletions.claimForPurge(familyId, now)) {
            long availableAt = lifecycle.purgeAvailableAt() == null ? now : lifecycle.purgeAvailableAt();
            int remaining = (int) Math.max(0, (availableAt - now + 999) / 1000);
            if (remaining > 0) {
                throw BizException.forbidden(3013, "冷静期还剩 " + remaining + " 秒，暂时无法删除");
            }
            // 到期时间已过却还是影响 0 行：状态刚被别人改掉（撤销/并发确认）
            throw BizException.conflict(5009, "家庭状态已变更，请刷新后重试");
        }

        // 同步部分到此为止。「所有人都看不到」的确切时刻就是下面这一句：
        // 成员关系一断，所有访问都落到 requireMember 的 404（含创建者自己）
        int ejected = deletions.ejectMembers(familyId, now);
        deletions.zeroMembers(familyId, now);
        int revoked = deletions.revokePendingInvites(familyId);
        log.info("家庭确认删除 familyId={} by={} 移出成员={} 撤销邀请={}，等待后台遍历",
                familyId, userId, ejected, revoked);

        return FamilyDeletionView.of(requireLifecycle(familyId), false, now);
    }

    // ------------------------------------------------------------------ 内部

    private FamilyLifecycle requireLifecycle(long familyId) {
        return deletions.findLifecycle(familyId)
                .orElseThrow(() -> BizException.notFound(4004, "家庭不存在"));
    }

    /**
     * 冷静期天数：{@code family_purge_delay_days}，强制夹在 7–30 之间。
     *
     * <p>夹逼放在读取处而不是配置校验处：配置可以被直接改库，也可能来自历史数据。
     * "配置错了就把冷静期变成 0 天"是最不该发生的失败模式。
     */
    private int delayDays() {
        String raw = config.value("family_purge_delay_days");
        if (raw == null || raw.isBlank()) {
            return MIN_DELAY_DAYS;
        }
        try {
            int days = Integer.parseInt(raw.trim());
            return Math.min(MAX_DELAY_DAYS, Math.max(MIN_DELAY_DAYS, days));
        } catch (NumberFormatException ex) {
            log.warn("配置 family_purge_delay_days 不是整数：{}，使用下限 {} 天", raw, MIN_DELAY_DAYS);
            return MIN_DELAY_DAYS;
        }
    }
}
