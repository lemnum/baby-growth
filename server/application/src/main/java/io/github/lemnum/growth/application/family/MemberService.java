package io.github.lemnum.growth.application.family;

import io.github.lemnum.growth.application.error.BizException;
import io.github.lemnum.growth.application.model.Views.MemberItem;
import io.github.lemnum.growth.application.model.Views.MemberRelation;
import io.github.lemnum.growth.application.model.Views.MemberRow;
import io.github.lemnum.growth.application.model.Views.MemberView;
import io.github.lemnum.growth.application.model.Views.RolePermissionMatrix;
import io.github.lemnum.growth.application.model.Views.RolePermissionView;
import io.github.lemnum.growth.application.model.Views.RoleView;
import io.github.lemnum.growth.application.port.FamilyStore;
import java.time.Clock;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 家庭成员与家庭开关。
 *
 * <p>三条规则决定了这里的写法：
 * <ol>
 *   <li><b>成员只能是"离开"，不能是"删除"</b>。{@code status} 改成 removed/left，行留着——
 *       被移除者的日记要还在（他写的内容不会因为被踢出家庭就消失），成员历史也要能追溯。</li>
 *   <li><b>创建者没有退出路径</b>。他要么转让、要么删除家庭（02 §4 S10）。
 *       所以"移除自己"和"退出家庭"对 owner 都是 3010，而不是一个能点但会失败的按钮。</li>
 *   <li><b>冷静期只锁写操作，不锁退出</b>。退出是账号权利，不该被家庭状态锁住 7 天（02 §6）。
 *       所以 {@link #leave} 的 {@code requireMember} 传的是 {@code writable=false}。</li>
 * </ol>
 */
@Service
public class MemberService {

    private static final Logger log = LoggerFactory.getLogger(MemberService.class);

    /** 成员备注长度上限。成员卡片一行放得下，不会再截断显示，所以超了直接拒。 */
    private static final int REMARK_MAX = 20;

    private final FamilyStore families;
    private final FamilyService familyService;
    private final Clock clock;

    public MemberService(FamilyStore families, FamilyService familyService, Clock clock) {
        this.families = families;
        this.familyService = familyService;
        this.clock = clock;
    }

    /**
     * 成员列表。
     *
     * <p>读操作不要求家庭 {@code writable}：冷静期内的家庭也要能让成员看到"还有谁在这个家"，
     * 否则用户只能看到一条"已申请删除"的横幅，连去找谁商量都做不到。
     *
     * <p>{@code role} 只回给创建者（{@code null} 表示"不该让你看"，前端别自己补默认值）：
     * 角色档位是管理信息，普通成员看到"我是 kid、他是 parent"只会变成一次无意义的比较，
     * 又不能自己改。{@code isOwner} 仍然回给所有人——"谁是创建者"是家庭里人人都知道的事实，
     * 不是权限档位，藏了反而让"为什么他能删家庭我不能"变得没法解释。
     */
    public List<MemberItem> members(long userId, long familyId) {
        MemberView me = familyService.requireMember(familyId, userId, false);
        List<MemberRow> rows = families.listMembers(familyId);
        if (rows.isEmpty()) {
            return List.of();
        }

        Map<Long, List<MemberRelation>> byMember = new LinkedHashMap<>();
        for (MemberRelation relation : families.listRelations(rows.stream().map(MemberRow::memberId).toList())) {
            byMember.computeIfAbsent(relation.memberId(), key -> new ArrayList<>()).add(relation);
        }

        return rows.stream()
                .map(row -> new MemberItem(
                        row.memberId(),
                        row.userId(),
                        row.username(),
                        row.nickname(),
                        me.owner() ? row.role() : null,
                        row.isOwner(),
                        row.joinedAt(),
                        row.userId() == userId,
                        // 服务端算好"能不能移除"：创建者不能移除自己，也不该给"移除创建者"留按钮位置
                        me.owner() && !row.isOwner() && row.userId() != userId,
                        // 备注只回给创建者（本人也拿不到）：前端拿到 null 就画不出来，
                        // 不必再写一遍"我是不是创建者"的判断
                        me.owner() ? row.remark() : null,
                        // 给自己写备注没有意义（"我怎么称呼我自己"），入口也不该出现在我这一行
                        me.owner() && row.userId() != userId,
                        List.copyOf(byMember.getOrDefault(row.memberId(), List.of()))))
                .toList();
    }

    /**
     * 移除成员（创建者）。
     *
     * <p>CAS 失败返回 409 而不是静默成功：两个端同时点"移除"时，第二次必须让调用方知道
     * "你要移的人已经不在了"，否则两个人都以为自己删掉了。
     */
    @Transactional
    public void removeMember(long userId, long familyId, long memberId) {
        MemberView me = familyService.requireMember(familyId, userId, true);
        if (!me.owner()) {
            throw BizException.forbidden(3007, "只有家庭创建者可以移除成员");
        }

        MemberRow target = families.listMembers(familyId).stream()
                .filter(row -> row.memberId() == memberId)
                .findFirst()
                .orElseThrow(() -> BizException.notFound(4008, "成员不存在或已离开该家庭"));
        if (target.isOwner()) {
            throw BizException.forbidden(3010, "不能移除家庭创建者，请先转让或删除家庭");
        }

        long now = clock.millis();
        if (!families.markMemberLeft(familyId, memberId, "removed", "kicked", now)) {
            throw BizException.conflict(5006, "该成员已不在这个家庭里");
        }
        families.recountMembers(familyId, now);
        log.info("成员被移除 familyId={} memberId={} userId={} by={}",
                familyId, memberId, target.userId(), userId);
    }

    /**
     * 主动退出。
     *
     * <p>{@code writable=false} 是有意的：家庭进入冷静期后写操作全禁，但退出是账号权利
     * （02 §6"唯一例外"）。锁住它等于把一个想离开的人按在只读页面里 7 天。
     */
    @Transactional
    public void leave(long userId, long familyId) {
        MemberView me = familyService.requireMember(familyId, userId, false);
        if (me.owner()) {
            throw BizException.forbidden(3010, "家庭创建者不能退出，请先转让或删除家庭");
        }

        long now = clock.millis();
        if (!families.markMemberLeft(familyId, me.id(), "left", "left", now)) {
            throw BizException.conflict(5006, "你已经不在这个家庭里了");
        }
        families.recountMembers(familyId, now);
        log.info("成员主动退出 familyId={} userId={}", familyId, userId);
    }

    /**
     * 角色权限矩阵：任何成员都能看（前端据此渲染按钮），冷静期也能看。
     *
     * <p>返回"角色 Tab + 格子"整包，而不是让前端拿角色列表自己叉乘：叉乘要两层循环，
     * 写在前端就等于把"哪些项可配"这份清单也搬到了前端。
     */
    public RolePermissionMatrix rolePermissions(long userId, long familyId) {
        familyService.requireMember(familyId, userId, false);
        return matrix(familyId);
    }

    /**
     * 整包更新角色权限（创建者）。
     *
     * <p>整包而不是单项：配置页一屏就是全部格子，逐格提交只会多 N 次往返和 N 种失败组合。
     *
     * <p>只接受本家庭已有的角色 + {@link FamilyService#SWITCHABLE_PERMS} 里的权限项：
     * 传了别的直接 400，而不是静默忽略——静默忽略会让前端以为"改了但没生效"是后端 bug。
     */
    @Transactional
    public RolePermissionMatrix updateRolePermissions(long userId, long familyId,
                                                      List<RolePermissionView> updates) {
        MemberView me = familyService.requireMember(familyId, userId, true);
        if (!me.owner()) {
            throw BizException.forbidden(3007, "只有家庭创建者可以修改角色权限");
        }
        if (updates == null || updates.isEmpty()) {
            throw BizException.badRequest(1020, "请至少提交一项权限");
        }

        Set<String> known = new HashSet<>();
        for (RoleView role : families.listRoles(familyId)) {
            known.add(role.roleCode());
        }

        long now = clock.millis();
        for (RolePermissionView update : updates) {
            if (update.roleCode() == null || !known.contains(update.roleCode())) {
                throw BizException.badRequest(1020, "角色不存在：" + update.roleCode());
            }
            if (update.permCode() == null || !FamilyService.SWITCHABLE_PERMS.contains(update.permCode())) {
                throw BizException.badRequest(1020, "不支持修改该权限项：" + update.permCode());
            }
            if (!families.updateRolePermission(familyId, update.roleCode(), update.permCode(),
                    update.allow(), userId, now)) {
                // 21 行是建家庭时拷满的，缺行意味着数据被外力删过——宁可报错也不悄悄补行
                throw new BizException(500, 9000, "家庭权限数据异常，请联系管理员");
            }
        }
        log.info("角色权限更新 familyId={} by={} items={}", familyId, userId, updates.size());
        return matrix(familyId);
    }

    /**
     * 改成员角色（创建者）。
     *
     * <p>不校验"家庭至少有一个家长"：一个家庭只剩创建者和亲友是合法状态。
     * <p>创建者那一行不能在这里改：他的身份变更只能走转让，转让会同时改 {@code owner_member_id}，
     * 而这里只改 role——直接改会让两个字段打架。
     */
    @Transactional
    public void updateMemberRole(long userId, long familyId, long memberId, String roleCode) {
        MemberView me = familyService.requireMember(familyId, userId, true);
        if (!me.owner()) {
            throw BizException.forbidden(3007, "只有家庭创建者可以修改成员角色");
        }
        if (roleCode == null || roleCode.isBlank()) {
            throw BizException.badRequest(1020, "请选择角色");
        }
        boolean known = families.listRoles(familyId).stream()
                .anyMatch(role -> role.roleCode().equals(roleCode));
        if (!known) {
            throw BizException.badRequest(1020, "角色不存在：" + roleCode);
        }

        MemberRow target = families.listMembers(familyId).stream()
                .filter(row -> row.memberId() == memberId)
                .findFirst()
                .orElseThrow(() -> BizException.notFound(4008, "成员不存在或已离开该家庭"));
        if (target.isOwner()) {
            throw BizException.forbidden(3011, "创建者的身份变更请走转让，不能直接改角色");
        }

        if (families.updateMemberRole(familyId, memberId, roleCode) != 1) {
            throw BizException.conflict(5006, "该成员已不在这个家庭里");
        }
        log.info("成员角色变更 familyId={} memberId={} role={} by={}",
                familyId, memberId, roleCode, userId);
    }

    /**
     * 写成员备注（创建者私有）。
     *
     * <p>备注是创建者本人的记忆辅助（"外婆""二姨"），<b>不是</b>家庭内公开的称谓：
     * 所以它既不经过权限开关（不占用 {@code diary.post} 这类能力），也不对别的成员可见。
     * 唯一判据是"我是不是这个家的创建者"。
     *
     * <p>传空串或纯空白 = 清除备注，落库写 {@code NULL}：让"没备注"只有一种表示，
     * 前端画不画那一行只判 null 就够了。长度上限 20 与家庭名一致——一行卡片放得下。
     *
     * @param remark 备注文本，null / 空白表示清除
     */
    @Transactional
    public void setMemberRemark(long userId, long familyId, long memberId, String remark) {
        MemberView me = familyService.requireMember(familyId, userId, true);
        if (!me.owner()) {
            throw BizException.forbidden(3007, "只有家庭创建者可以给成员备注");
        }
        if (memberId == me.id()) {
            // 自己那一行没有备注入口，直接拒掉：允许的话，同一个人转让后这条备注会变成
            // 别人看不见的孤儿数据
            throw BizException.badRequest(1020, "不能给自己写备注");
        }

        String normalized = normalizeRemark(remark);
        if (normalized != null && normalized.length() > REMARK_MAX) {
            // 不静默截断：截到一半的备注（"外婆家的二"）用户自己都看不懂是被改了还是没保存
            throw BizException.badRequest(1020, "备注最多 " + REMARK_MAX + " 个字");
        }
        if (families.updateMemberRemark(familyId, memberId, normalized) != 1) {
            throw BizException.notFound(4008, "成员不存在或已离开该家庭");
        }
        log.info("成员备注更新 familyId={} memberId={} by={} empty={}",
                familyId, memberId, userId, normalized == null);
    }

    /** 空白归一成 null：让"没备注"只有一种表示，前端判 null 就够。 */
    private static String normalizeRemark(String remark) {
        if (remark == null) {
            return null;
        }
        String trimmed = remark.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    /** 角色 Tab + 按「角色顺序 × 权限顺序」拍平的格子。顺序固定，前端整包渲染不会跳。 */
    private RolePermissionMatrix matrix(long familyId) {
        List<RoleView> roles = families.listRoles(familyId);
        Map<String, RolePermissionView> byKey = new LinkedHashMap<>();
        for (RolePermissionView row : families.listRolePermissions(familyId)) {
            byKey.put(row.roleCode() + "|" + row.permCode(), row);
        }
        List<RolePermissionView> ordered = new ArrayList<>(
                roles.size() * FamilyService.SWITCHABLE_PERMS.size());
        for (RoleView role : roles) {
            for (String perm : FamilyService.SWITCHABLE_PERMS) {
                RolePermissionView row = byKey.get(role.roleCode() + "|" + perm);
                if (row != null) {
                    ordered.add(row);
                }
            }
        }
        return new RolePermissionMatrix(List.copyOf(roles), List.copyOf(ordered));
    }
}
