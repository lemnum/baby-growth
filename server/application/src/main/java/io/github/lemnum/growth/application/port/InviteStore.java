package io.github.lemnum.growth.application.port;

import io.github.lemnum.growth.application.model.Views.InviteView;
import java.util.List;
import java.util.Optional;

/**
 * 邀请域出站端口。
 *
 * <p>邀请是"单点定向"的（02 §3）：一条记录对应一个具体对象（手机号/邮箱/用户名），
 * 接受一次就作废，没有 {@code max_uses} / {@code used_count}。所以这里的每个写操作都是 CAS：
 * 一条 pending 邀请只能被消费一次，无论是被接受、拒绝还是撤销。
 *
 * <p><b>过期不改库</b>：判定一律用 {@code expire_at > now}（07 §4 第 1 步）。
 * 定时把过期邀请刷成 {@code expired} 需要任务、还有延迟窗口，而延迟窗口里用户点"接受"
 * 就会成功——那是比"列表里多一条过期邀请"严重得多的问题。
 */
public interface InviteStore {

    /**
     * 建一条 pending 邀请。
     *
     * @param inviteeUserId 已匹配到账号时填，未注册（手机号预邀请）填 null
     * @param remark 创建者顺手写的成员备注（已归一：空白为 null、不超过 20 字），接受时落到成员行
     * @return 邀请 id
     */
    long createInvite(long familyId, String inviteeType, String inviteeValue, Long inviteeUserId,
                      String presetRole, Long childId, String remark,
                      long expireAt, long createdBy, long now);

    Optional<InviteView> findInvite(long inviteId, long now);

    /**
     * 该家庭发出、仍待处理的邀请（创建者视图）。
     *
     * <p>过滤 {@code expire_at > now}：过期的留在列表里就是一个"点了报 4007"的死按钮。
     */
    List<InviteView> listPendingOfFamily(long familyId, long now);

    /**
     * 该家庭近 {@code since} 以来发出的邀请，**全状态**（创建者的回执列表）。
     *
     * <p>「已发出」原来只返回 pending，于是对方一接受/拒绝，那条邀请就从列表里凭空消失——
     * 邀请方无法区分"她还没看到"、"她拒绝了"和"过期了"，只能线下问。这个查询就是补这个缺口。
     *
     * <p>排序把仍待处理的顶在最前（它们才是要动手的），{@code limit} 防一个老家庭一次拉出全部历史。
     */
    List<InviteView> listRecentOfFamily(long familyId, long since, long now, int limit);

    /**
     * 发给我的待处理邀请（被邀请人视图）。
     *
     * <p>匹配规则是"user_id 相等 **或** 预邀请 + 我的身份标识相符"：
     * 用手机号预邀请时对方还没注册，{@code invitee_user_id} 为空，只按 user_id 查会让
     * 对方注册完看不到邀请（07 §4 第 2 步的兜底匹配就是为这个存在的）。
     * 这里直接在查询里做，不依赖"注册后回填"那条异步链路——回填失败就永远看不到，
     * 而这条 SQL 是幂等的。
     */
    List<InviteView> listPendingForUser(long userId, long now);

    /** 同一家庭对同一标识是否已有 pending（{@code ux_invite_pending} 的前置判断，用于给友好提示）。 */
    boolean existsPending(long familyId, String inviteeType, String inviteeValue);

    /**
     * 接受：{@code pending → accepted}，写 {@code accepted_at} 与 {@code accepted_member_id}。
     *
     * <p>影响 0 行 = 已被别人接受/已拒绝/已撤销/刚好过期，统一 409。
     */
    boolean acceptInvite(long inviteId, long memberId, long now);

    /** 被邀请人拒绝：{@code pending → rejected}。影响 0 行 = 已被处理。 */
    boolean rejectInvite(long inviteId, long now);

    /** 创建者撤销：{@code pending → revoked}。影响 0 行 = 已被对方处理。 */
    boolean revokeInvite(long inviteId, long familyId, long now);
}
