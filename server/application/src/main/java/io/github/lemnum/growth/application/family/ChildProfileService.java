package io.github.lemnum.growth.application.family;

import io.github.lemnum.growth.application.error.BizException;
import io.github.lemnum.growth.application.model.Views.ChildBrief;
import io.github.lemnum.growth.application.model.Views.ChildDetail;
import io.github.lemnum.growth.application.model.Views.ChildRelationItem;
import io.github.lemnum.growth.application.model.Views.ChildView;
import io.github.lemnum.growth.application.model.Views.MemberRelation;
import io.github.lemnum.growth.application.model.Views.MemberView;
import io.github.lemnum.growth.application.port.FamilyStore;
import io.github.lemnum.growth.common.domain.family.ChildProfileRules;
import io.github.lemnum.growth.common.domain.shared.CivilDay;
import java.time.Clock;
import java.util.List;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 宝宝档案：详情、编辑、删除，以及"家人怎么称呼他"。
 *
 * <p>四件事放在一起，是因为它们共用同一个页面与同一条权限主线（谁是这个家的创建者），
 * 拆开会让"改名归 FamilyService、删档归 MemberService"这类切分变得无法解释。
 *
 * <p>三条定得比较硬的规则：
 * <ol>
 *   <li><b>删除档案前必须先清空它名下的活跃日记</b>。日记的 {@code child_id} 是软引用，
 *       档案一删，那些日记就变成"首页没有入口、只能靠回收站列表找到"的孤儿。
 *       静默把它们扔进回收站是一次点击删掉几十条内容的另一种写法。</li>
 *   <li><b>删除档案要级联清掉绑定与称谓</b>。只删档案会让 {@code isChildBound} 永远返回 true：
 *       那个孩子再也绑不回任何档案，别人也绑不上这个 id，而没有任何接口能修。</li>
 *   <li><b>称谓是"成员 × 宝宝"的一条记录，不是成员字段</b>（02 §1）。一家两个孩子时，
 *       "妈妈"对两个孩子各是一条。</li>
 * </ol>
 */
@Service
public class ChildProfileService {

    private static final Logger log = LoggerFactory.getLogger(ChildProfileService.class);

    /** 称谓长度上限。够写"姥姥""姥爷""干妈""大姨"，再长就是一句话了。 */
    private static final int RELATION_MAX = 10;

    private static final long DAY_MILLIS = 24 * 3600_000L;

    /** 申请删除到真正移出家庭的等待天数。申请时快照到 {@code purge_at}，改规则不追溯旧数据。 */
    public static final int PENDING_DELETE_DAYS = 7;

    /**
     * 称谓白名单。前端只给这些候选，「其他」落库成"家人"，不允许自由输入。
     *
     * <p>{@code 本人} 不在前端候选里，但它是小孩绑定档案时系统自动写的（InviteService），
     * 也在库里合法存在；创建者想把一个称谓改回"本人"时不该被拦，所以留在白名单中。
     *
     * <p><b>存量不屈从</b>：历史数据里可能有"干妈"等自定义称谓，读接口照常显示，
     * 只是不能再写回这类值——与"不改存量"的口径一致。
     */
    public static final Set<String> RELATION_CHOICES = Set.of(
            "爸爸", "妈妈", "爷爷", "奶奶", "外公", "外婆", "哥哥", "姐姐", "弟弟", "妹妹", "家人", "本人");

    private final FamilyStore families;
    private final FamilyService familyService;
    private final Clock clock;

    public ChildProfileService(FamilyStore families, FamilyService familyService, Clock clock) {
        this.families = families;
        this.familyService = familyService;
        this.clock = clock;
    }

    /**
     * 宝宝档案详情：编辑页回填 + 称谓管理共用。
     *
     * <p>读操作不要求家庭 {@code writable}：冷静期里成员仍要能看到宝宝资料（07 §2.2）。
     */
    public ChildDetail detail(long userId, long familyId, long childId) {
        MemberView me = familyService.requireMember(familyId, userId, false);
        ChildView child = familyService.requireChild(familyId, childId);
        return build(me, child);
    }

    /**
     * 编辑宝宝档案。整包替换（姓名 + 性别 + 生日），与日记编辑同一套语义。
     *
     * <p>谁能改：创建者恒可；家长/小孩看 {@code child.edit} 开关（02 §S6）。
     * 注意开关是<b>家庭级</b>的，不给"某个成员单独授权"——那会让"为什么他能改我不能"
     * 变成一件要去成员页翻开关才知道的事。
     */
    @Transactional
    public ChildDetail update(long userId, long familyId, long childId,
                              String name, String gender, String birthday,
                              Long avatarFileId, Long backgroundFileId,
                              Double avatarFocusX, Double avatarFocusY, Double avatarZoom,
                              Double backgroundFocusX, Double backgroundFocusY, Double backgroundZoom) {
        MemberView me = familyService.requireMember(familyId, userId, true);
        familyService.requireChildWritable(familyId, childId);
        requireChildEdit(me, familyId);

        String trimmedName = ChildProfileRules.requireName(name);
        String normalizedBirthday = ChildProfileRules.normalizeBirthday(birthday, today());
        String normalizedGender = ChildProfileRules.normalizeGender(gender);
        requireOwnImage(familyId, avatarFileId, "头像");
        requireOwnImage(familyId, backgroundFileId, "背景");

        // 焦点是视图配置，不是图本身：非法值不报错（用户看不到、也不该因为一个坐标失败整包保存），
        // 静默回落到居中。缺失（老前端不传）同样回落，保持存量行为。
        double afx = normalizeFocus(avatarFocusX);
        double afy = normalizeFocus(avatarFocusY);
        double bfx = normalizeFocus(backgroundFocusX);
        double bfy = normalizeFocus(backgroundFocusY);
        // 倍率同理：1.0 就是 cover 铺满（旧行为），小于 1 会露底、大于 4 糊得没法看，两头夹住。
        double az = normalizeZoom(avatarZoom);
        double bz = normalizeZoom(backgroundZoom);

        // CAS 失败只有一种解释：档案在我们读完详情到写下去之间被删了。返回 404 而不是静默成功，
        // 否则前端会把"改成功了"的旧数据继续显示一屏。
        if (!families.updateChild(familyId, childId, trimmedName, normalizedGender,
                normalizedBirthday, avatarFileId, backgroundFileId,
                afx, afy, az, bfx, bfy, bz, clock.millis())) {
            throw BizException.notFound(4005, "宝宝档案不存在");
        }
        return build(me, familyService.requireChild(familyId, childId));
    }

    /** 焦点坐标归一到 [0,1]；null / NaN / 越界一律回落居中 0.5。 */
    private static double normalizeFocus(Double value) {
        if (value == null || !Double.isFinite(value)) {
            return 0.5;
        }
        return Math.max(0.0, Math.min(1.0, value));
    }

    /** 缩放倍率归一到 [1,4]；null / NaN / 越界一律回落 1.0（cover 铺满，与迁移前一致）。 */
    private static double normalizeZoom(Double value) {
        if (value == null || !Double.isFinite(value)) {
            return 1.0;
        }
        return Math.max(1.0, Math.min(4.0, value));
    }

    /**
     * 整包重排宝宝展示顺序（权限同编辑档案）。
     *
     * <p>传的是<b>完整有序 id 列表</b>，不是"把 A 挪到 B 前面"这种增量指令：增量要先在服务端
     * 复现前端的拖动结果，两端排序一漂移就越挪越乱。集合不一致报 409 让前端重拉列表。
     */
    @Transactional
    public void reorder(long userId, long familyId, List<Long> childIds) {
        MemberView me = familyService.requireMember(familyId, userId, true);
        requireChildEdit(me, familyId);
        if (families.hasPendingChild(familyId)) {
            throw BizException.forbidden(3020, "有宝宝正在删除中，期间不能调整顺序");
        }
        if (childIds == null || childIds.isEmpty()) {
            throw BizException.badRequest(1044, "请传入完整的宝宝顺序");
        }
        if (!families.reorderChildren(familyId, childIds, clock.millis())) {
            throw BizException.conflict(5015, "宝宝列表已变化，请刷新后再排");
        }
        log.info("宝宝顺序已调整 familyId={} by={} 数量={}", familyId, userId, childIds.size());
    }

    /** 头像/背景必须是本家庭名下、状态正常的图（与家庭封面同一条规则）。 */
    private void requireOwnImage(long familyId, Long fileId, String label) {
        if (fileId != null && !families.isCoverCandidate(familyId, fileId)) {
            throw BizException.badRequest(1028, label + "图片不存在或不属于这个家庭");
        }
    }

    /**
     * 申请删除宝宝档案（只有创建者）：置为待删除，7 天后才真正移出家庭。
     *
     * <p><b>只拦「没有其他可用归属宝宝」的活跃日记</b>（403/3015）：这些日记一旦宝宝清理就会
     * 失去全部首页入口。与其他宝宝共享的日记不阻止删宝宝——到期清理时解除该宝宝关联、
     * 把主归属改派给剩余宝宝，日记继续留在其他宝宝首页（V26 多宝宝关联）。
     * 回收站里的日记不作为阻断条件——那些是用户主动删过的内容，清理时只解除关联并改派主归属。
     *
     * <p>返回整包详情而不是空：前端要立刻把这一行画成"删除中"（灰罩 + 名字后缀 + 撤销入口），
     * 再发一次详情请求既慢又会在弱网下闪回旧界面。
     *
     * <p>重复申请报 409/5016，不刷新倒计时：否则"再点一次"会把 7 天重新起算，
     * 用户永远等不到删除生效。
     */
    @Transactional
    public ChildDetail delete(long userId, long familyId, long childId) {
        MemberView me = familyService.requireMember(familyId, userId, true);
        if (!me.owner()) {
            throw BizException.forbidden(3007, "只有家庭创建者可以删除宝宝档案");
        }
        // 这里刻意用 requireChild 而不是 requireChildWritable：
        // "已经在待删除"要报 409/5016（点重了，倒计时不重置），不能报 3020（只读）
        familyService.requireChild(familyId, childId);
        if (families.findChildPendingPurgeAt(childId).isPresent()) {
            throw BizException.conflict(5016, "这个宝宝已申请删除，请勿重复操作");
        }

        int activeDiaries = families.countSoleActiveDiariesOfChild(childId);
        if (activeDiaries > 0) {
            throw BizException.forbidden(3015,
                    "「" + childName(familyId, childId) + "」名下还有 " + activeDiaries
                            + " 条记录只属于TA，先删除这些记录再删档案");
        }

        long now = clock.millis();
        long purgeAt = now + PENDING_DELETE_DAYS * DAY_MILLIS;
        if (!families.requestChildDelete(familyId, childId, userId, now, purgeAt)) {
            if (families.findChildPendingPurgeAt(childId).isPresent()) {
                throw BizException.conflict(5016, "这个宝宝已申请删除，请勿重复操作");
            }
            // 并发下另一个端真的把档案清掉了：404 而不是 200
            throw BizException.notFound(4005, "宝宝档案不存在");
        }
        log.info("宝宝档案申请删除 familyId={} childId={} by={} 到期={}",
                familyId, childId, userId, purgeAt);
        return build(me, familyService.requireChild(familyId, childId));
    }

    /**
     * 撤销删除（只有创建者）：把待删除状态清掉，档案恢复正常。
     *
     * <p>用 {@code requireMember(..., false)}：家庭正在冷静期时也允许撤销——
     * 保护数据优先于流程严格（与家庭删除的撤销同一口径）。
     * 到期那一刻与后台清理抢同一行时由 SQL CAS 决定胜负：清理先到就报 409，
     * 撤销先到则后台的下一次扫描不再看到它。
     */
    @Transactional
    public ChildDetail cancelDelete(long userId, long familyId, long childId) {
        MemberView me = familyService.requireMember(familyId, userId, false);
        if (!me.owner()) {
            throw BizException.forbidden(3007, "只有家庭创建者可以撤销删除宝宝档案");
        }
        familyService.requireChild(familyId, childId);

        long now = clock.millis();
        if (!families.cancelChildDelete(familyId, childId, now)) {
            throw BizException.conflict(5017, "这个宝宝当前不在删除中，无需撤销");
        }
        log.info("宝宝档案撤销删除 familyId={} childId={} by={}", familyId, childId, userId);
        return build(me, familyService.requireChild(familyId, childId));
    }

    /**
     * 解绑小孩账号（仅创建者）。
     *
     * <p>做三件事：解除绑定、清掉"本人"关系、把那个账号请出家庭。
     * 只解绑不移人的话，对方会停在"在家庭里、但没有任何宝宝"的状态——
     * 那正是 02 §S7 的简化流程要消灭的中间态。
     *
     * <p>解绑之后这个档案可以重新被邀请绑定：{@code ux_binding_child} 与
     * {@code ux_binding_user} 都是 {@code (…, deleted_seq)} 上的唯一索引，
     * 逻辑删除过的行不会挡路（这也是为什么解绑写 {@code deleted_seq = id}）。
     *
     * <p><b>不影响内容</b>：那个孩子发过的日记留在家庭里（作者是他，仍然显示昵称），
     * 与"移除成员"的口径一致——人走了，记录不跟着消失。
     */
    @Transactional
    public ChildDetail unbind(long userId, long familyId, long childId) {
        MemberView me = familyService.requireMember(familyId, userId, true);
        if (!me.owner()) {
            throw BizException.forbidden(3007, "只有家庭创建者可以解绑小孩账号");
        }
        familyService.requireChildWritable(familyId, childId);

        if (!families.unbindChildAccount(familyId, childId, userId, clock.millis())) {
            // 并发下另一个端刚刚解过。409 而不是 200：前端拿到的详情会显示"未绑定"，
            // 而 200 会让它以为是自己解成功的
            throw BizException.conflict(5010, "这个宝宝档案没有绑定账号，无需解绑");
        }
        log.info("小孩账号已解绑 familyId={} childId={} by={}", familyId, childId, userId);
        return build(me, familyService.requireChild(familyId, childId));
    }

    /**
     * 设置（或清除）某个家人对这个宝宝的称谓。
     *
     * <p><b>只有创建者能改，包括改自己那一条。</b>早先按 06 F23 放宽过一格（家长可改自己），
     * 但称谓区现在整块只对创建者渲染——普通成员页面上根本没有这个入口。
     * 服务端必须同口径收回来：留着"自己那条能改"的旁路，等于前端藏了、接口还开着，
     * 越过页面直接发请求仍能改写，两处判定就永远对不上（改自己那行的 403 也会莫名其妙消失）。
     *
     * <p>小孩同样走这一条：称谓由接受邀请绑定档案时写"本人"，创建者以外谁都不能动。
     *
     * @param relation 为 null 或空白表示清除，落库写 {@code NULL}（显示"家庭成员"）
     */
    @Transactional
    public ChildDetail setRelation(long userId, long familyId, long childId, long memberId,
                                   String relation) {
        MemberView me = familyService.requireMember(familyId, userId, true);
        familyService.requireChildWritable(familyId, childId);

        // 先校验目标成员属于这个家庭（不信任前端传的 memberId），再判权限：
        // 顺序反了会让"别家的 memberId"先拿到 403 而不是 4008，排查时看不出是传参问题
        requireMemberOfFamily(familyId, memberId, childId);
        if (!me.owner()) {
            throw BizException.forbidden(3007, "只有家庭创建者可以设置家人称谓");
        }

        String normalized = normalizeRelation(relation);
        families.upsertRelation(familyId, memberId, childId, normalized, userId, clock.millis());
        return build(me, familyService.requireChild(familyId, childId));
    }

    // ------------------------------------------------------------------ 内部

    private ChildDetail build(MemberView me, ChildView child) {
        long childId = child.id();
        List<ChildRelationItem> rows = families.listRelationsOfChild(child.familyId(), childId);
        ChildBrief brief = families.findChildBrief(childId).orElse(null);

        // 冷静期（3012）不会走到这里：switchAllows 只读开关表，不判家庭状态。
        // 而"能不能改"必须包含"这个家庭现在是不是只读"，否则横幅写着"仅可查看"、
        // 下面的编辑按钮还是亮的。待删除同理：只读要一次性体现在所有 can* 上。
        boolean writable = me.active();
        Long purgeAt = families.findChildPendingPurgeAt(childId).orElse(null);
        boolean pending = purgeAt != null;
        boolean editable = writable && !pending;
        boolean canEdit = editable && familyService.switchAllows(child.familyId(), me, "child.edit");
        boolean canDelete = editable && me.owner();
        boolean canCancelDelete = writable && pending && me.owner();

        // 角色档位只回给创建者（同成员列表、点赞/评论列表的口径）：普通成员拿到 null。
        // isOwner 谁都能看——"谁是创建者"是家里公开的事实，藏了反而解释不了谁能删家庭。
        List<ChildRelationItem> relations = rows.stream()
                .map(row -> new ChildRelationItem(row.memberId(), row.userId(), row.nickname(),
                        me.owner() ? row.role() : null, row.isOwner(),
                        row.relation(), row.memberId() == me.id(),
                        editable && canEditRelation(me, row)))
                .toList();

        boolean bound = families.findBoundUserId(childId).isPresent();
        return new ChildDetail(child.id(), child.familyId(), child.name(),
                brief == null ? "unknown" : brief.gender(), child.birthday(),
                brief == null ? 1 : brief.birthOrder(),
                brief == null ? 1 : brief.sortOrder(),
                brief == null ? null : brief.avatarFileId(), brief == null ? null : brief.avatarUrl(),
                brief == null ? null : brief.backgroundFileId(), brief == null ? null : brief.backgroundUrl(),
                brief == null ? 0.5 : brief.avatarFocusX(), brief == null ? 0.5 : brief.avatarFocusY(),
                brief == null ? 1.0 : brief.avatarZoom(),
                brief == null ? 0.5 : brief.backgroundFocusX(), brief == null ? 0.5 : brief.backgroundFocusY(),
                brief == null ? 1.0 : brief.backgroundZoom(),
                bound,
                families.countActiveDiariesOfChild(childId),
                pending, purgeAt, canCancelDelete,
                canEdit, canDelete, editable && me.owner() && bound, editable, relations);
    }

    /**
     * 能不能改这条称谓：<b>只有创建者</b>，自己那条也一样。
     *
     * <p>与 {@link #setRelation} 的判定保持同一份逻辑——两处不一致的后果是
     * "按钮亮着但点了 403"，而用户会以为是网络问题。
     */
    private boolean canEditRelation(MemberView me, ChildRelationItem row) {
        return me.active() && me.owner();
    }

    private boolean canEditChild(MemberView me, long familyId) {
        return familyService.switchAllows(familyId, me, "child.edit");
    }

    private void requireChildEdit(MemberView me, long familyId) {
        // 不在这里判家庭状态：requireMember(writable=true) 已经拦过冷静期（3012）。
        // 两处都判会让"没权限"与"这阵子不让改"抢同一个错误码，用户看不出该找谁。
        if (!canEditChild(me, familyId)) {
            throw BizException.forbidden(3007, "创建者已关闭编辑宝宝档案的权限");
        }
    }

    /**
     * 目标成员必须在这个家庭里且 active。
     *
     * <p>不信任前端传的 memberId：称谓表的 {@code family_id} 是冗余列，
     * 传一个别人家的 memberId 会让这条关系挂到两个家庭之间。
     */
    private ChildRelationItem requireMemberOfFamily(long familyId, long memberId, long childId) {
        return families.listRelationsOfChild(familyId, childId).stream()
                .filter(row -> row.memberId() == memberId)
                .findFirst()
                .orElseThrow(() -> BizException.notFound(4008, "成员不存在或已离开该家庭"));
    }

    /** 今天（东八区自然日），用于生日不晚于今天的校验。 */
    private CivilDay today() {
        return CivilDay.ofLocalMillis(clock.millis(), FamilyService.ZONE_OFFSET_MINUTES);
    }

    private static String normalizeRelation(String relation) {
        if (relation == null) {
            return null;
        }
        String value = relation.trim();
        if (value.isEmpty()) {
            return null;
        }
        if (value.length() > RELATION_MAX) {
            throw BizException.badRequest(1027, "称谓最多 " + RELATION_MAX + " 个字");
        }
        if (!RELATION_CHOICES.contains(value)) {
            throw BizException.badRequest(1042, "称谓只能从列表里选择");
        }
        return value;
    }

    private String childName(long familyId, long childId) {
        return families.findChild(childId).map(ChildView::name).orElse("宝宝");
    }
}
