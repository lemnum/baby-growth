package com.babygrowth.application.port;

import com.babygrowth.application.model.Views.ChildBrief;
import com.babygrowth.application.model.Views.ChildView;
import com.babygrowth.application.model.Views.FamilyCapacity;
import com.babygrowth.application.model.Views.MemberRow;
import com.babygrowth.application.model.Views.MemberRelation;
import com.babygrowth.application.model.Views.MemberView;
import com.babygrowth.application.model.Views.MyFamilyView;
import com.babygrowth.application.model.Views.SwitchView;
import java.util.List;
import java.util.Optional;

/**
 * 家庭域出站端口：家庭、成员、家庭开关、宝宝档案。
 *
 * <p>家庭开关只做读写，不做"默认值回填"——建家庭时就把 5 行插满，
 * 读路径上不再有 fallback 分支（07 §2.2 第 3 步）。
 */
public interface FamilyStore {

    long createFamily(String name, int maxMembers, long now);

    /** 建家庭时 owner_member_id 要等成员行插入后才知道，同一事务内回填。 */
    void setOwnerMember(long familyId, long memberId);

    long addMember(long familyId, long userId, String role, long now);

    /** 一次查全成员 + 家庭状态，避免两次往返。 */
    Optional<MemberView> findActiveMember(long familyId, long userId);

    /**
     * 「我的家庭」：我所在的 active/frozen 家庭 + 我的角色 + 实时成员数。
     *
     * <p>不含 purging（已在清理）与已删除的家庭。
     */
    List<MyFamilyView> listMyFamilies(long userId);

    /** 一次取回多个家庭的宝宝；{@code familyIds} 为空时调用方应短路，不要传进来。 */
    List<ChildBrief> listChildrenOfFamilies(List<Long> familyIds);

    /**
     * 用户**自己创建**的有效家庭数（配额校验）。
     *
     * <p>不包含作为家长/小孩被邀请加入的家庭：配额约束的是"能建几个家"，不是"能在几个家里"。
     */
    int countOwnedFamiliesOfUser(long userId);

    Optional<SwitchView> findSwitch(long familyId, String permCode);

    void addSwitch(long familyId, String permCode, boolean allowParent, boolean allowKid, long now);

    long addChild(long familyId, String name, String gender, String birthday,
                  int birthOrder, long createdBy, long now);

    Optional<ChildView> findChild(long childId);

    int countChildren(long familyId);

    // ------------------------------------------------------------------ 成员管理
    // 下面的方法服务于"成员列表 / 移除 / 退出 / 接受邀请"这一组用例。共同点是：
    // 凡是改变成员集合的写操作，都用 CAS 判影响行数，不靠"先查再改"——两个端同时点退出时，
    // 后到的那个必须失败，否则 member_count 会被减两次。

    /**
     * 成员列表（active）。带昵称、角色、加入时间。
     *
     * <p>排序固定为 owner 优先、再按加入时间：前端不该自己排，"谁是创建者"在列表里必须一眼可见。
     *
     * <p>返回 {@link MemberRow} 而不是视图对象：{@code mine} / {@code canRemove} 是权限判断，
     * 属于用例层；让 Store 算就得把"当前登录人"塞进查询参数，读操作会带上鉴权副作用。
     */
    List<MemberRow> listMembers(long familyId);

    /** 批量取身份关系。{@code memberIds} 为空时调用方应短路，不要传进来。 */
    List<MemberRelation> listRelations(List<Long> memberIds);

    /** 家庭的人数与上限。找不到家庭（或已删）返回空。 */
    Optional<FamilyCapacity> findCapacity(long familyId);

    /**
     * 成员离开：{@code status='removed'|'left'} + {@code exit_reason} + {@code left_at}。
     *
     * <p>只有 active 的行能被改（CAS）：两个人同时点"移除"时，第二次影响 0 行。
     * <b>不删行</b>：被移除者的日记要留着，成员历史也要能追溯（02 §…"重新加入 = 新记录"）。
     */
    boolean markMemberLeft(long familyId, long memberId, String status, String exitReason, long now);

    /**
     * 把 {@code member_count} 重算成实时值。
     *
     * <p>不用 {@code +1/-1}：加入与移除分布在两个用例里，任何一次漏调都会留下永久漂移，
     * 而 {@code member_count} 又是"家庭是否满员"的判断依据。重算一条 SQL，成本比修漂移低。
     */
    void recountMembers(long familyId, long now);

    /** 实时有效成员数（{@code status='active'}），满员判断的唯一数据源。 */
    int countActiveMembers(long familyId);

    /** 该宝宝是否已被某个账号绑定（kid 邀请要校验）。 */
    boolean isChildBound(long childId);

    /** 该用户在这个家庭里是否已经绑了别的宝宝（一个账号只能绑一个孩子）。 */
    boolean userHasBoundChild(long familyId, long userId);

    /**
     * 绑定小孩账号 + 写入"本人"关系。返回 false 表示撞了唯一约束（并发下另一个请求先绑上了）。
     *
     * @param memberId 新成员行 id，用来写关系；为 null 表示不写关系（当前不需要，留扩展位）
     */
    boolean bindChildAccount(long familyId, long childId, long userId, long boundBy, long now);

    void addRelation(long familyId, long memberId, long childId, String relation,
                     long createdBy, long now);

    // ------------------------------------------------------------------ 开关

    /** 该家庭全部开关（建家庭时插满 5 行，正常情况下不会缺）。 */
    List<SwitchView> listSwitches(long familyId);

    /** 整项替换：只改传进来的那一项，其余不动。 */
    boolean updateSwitch(long familyId, String permCode, boolean allowParent, boolean allowKid,
                         long updatedBy, long now);

    // ------------------------------------------------------------------ 转让创建者

    /**
     * 转让两步 CAS 的结果。
     *
     * <p>不用 {@code boolean}：两步是<b>分开</b>的 CAS，第一次成功第二次失败时，
     * 库里已经"没有 owner 了"——调用方必须知道是哪一步失败的，才能抛出异常让事务回滚。
     * 返回一个 {@code false} 什么都不做，会留下一个没人能管理的家庭。
     */
    record TransferStep(boolean demoted, boolean promoted) {

        public boolean ok() {
            return demoted && promoted;
        }
    }

    /**
     * 转让创建者：先降原 owner、再升目标、最后回填 {@code family.owner_member_id}。
     *
     * <p><b>三步必须在同一事务里</b>，顺序也不能换：{@code ux_member_owner} 是
     * "每家庭最多 1 个 active owner"的部分唯一索引，先升会中途撞两个 owner，
     * 而 SQLite 没有 deferred unique，只能靠语句顺序规避（06 I19）。
     *
     * <p>调用方拿到 {@link TransferStep} 后若 {@code !ok()} <b>必须抛异常</b>，
     * 让整个事务回滚——宁可"转让失败，什么都没变"，也不能"原 owner 降了、新 owner 没升上"。
     */
    TransferStep transferOwner(long familyId, long fromMemberId, long toMemberId);
}
