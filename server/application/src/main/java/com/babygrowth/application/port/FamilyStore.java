package com.babygrowth.application.port;

import com.babygrowth.application.model.Views.ChildBrief;
import com.babygrowth.application.model.Views.ChildRelationItem;
import com.babygrowth.application.model.Views.ChildView;
import com.babygrowth.application.model.Views.FamilyCapacity;
import com.babygrowth.application.model.Views.FamilyProfile;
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

    /**
     * 单个家庭的资料。{@code canEdit} 恒为 {@code false}——它取决于"谁在看"，
     * 由用例层重建（同 {@link #listRelationsOfChild} 的口径）。
     */
    Optional<FamilyProfile> findProfile(long familyId);

    /**
     * 改家庭名与封面（整包）。{@code coverFileId} 为 {@code null} 表示清除封面。
     *
     * <p>CAS 在 {@code deleted_seq = 0} 上：并发下家庭被删掉时影响 0 行，
     * 调用方必须据此回滚并报"状态已变更"，而不是把一条已删除的家庭改活。
     *
     * <p>第二个 CAS 在 {@code name_changed_at} 上：当天已经改过名时影响 0 行，
     * 调用方据此报 3019。两个条件都在 SQL 里，先查再写会让两端同时改过同一天。
     *
     * @param dayStart 东八区当天 0 点的毫秒时间戳；改封面的调用传 0 跳过改名 CAS
     * @return false 表示家庭已不存在，或当天已经改过名
     */
    boolean updateProfile(long familyId, String name, Long coverFileId,
                          long now, long dayStart);

    /** 最近一次改名的毫秒时间戳；从未改过返回 null。 */
    Long findNameChangedAt(long familyId);

    /**
     * 这张图能不能当这个家庭的封面：必须是本家庭名下、{@code status='normal'} 的资产。
     *
     * <p>不校验 {@code biz_type}：封面通常从相册里选，那张图的 {@code biz_type} 是
     * {@code diary}。要求"必须是 family_cover"等于逼着用户先传一张没人看得到的图。
     */
    boolean isCoverCandidate(long familyId, long coverFileId);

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
                  int birthOrder, int sortOrder, long createdBy, long now);

    Optional<ChildView> findChild(long childId);

    /**
     * 单条 {@link ChildBrief}：档案页要性别与排序，而 {@link #findChild} 的投影刻意只带三列
     * （它被发日记、相册、邀请三处热路径调用，多两列等于每次写入都多读两列）。
     */
    Optional<ChildBrief> findChildBrief(long childId);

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
     *
     * <p>实现上会把 {@code deleted_seq} 置成自身 id——不是删除，是为了腾出
     * {@code ux_member(family_id, user_id, deleted_seq)} 让同一个人能重新加入。
     * 只改 {@code status} 的话，重新受邀会撞唯一键，而错误会以"宝宝档案已被绑定"的样子出现。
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

    // ------------------------------------------------------------------ 宝宝档案（编辑 / 删除 / 称谓）

    /**
     * 改名 + 性别 + 生日。整包替换，与日记编辑同一套语义。
     *
     * <p>CAS 在 {@code deleted_seq = 0} 上：两个端同时编辑、其中一个先删了档案，
     * 后到的那个必须影响 0 行，而不是把一条已删除的档案改活。
     *
     * <p>{@code birth_order} 不动：它是"第几个宝宝"的稳定标识，改名不该让顺序跳位。
     */
    boolean updateChild(long familyId, long childId, String name, String gender,
                        String birthday, Long avatarFileId, Long backgroundFileId, long now);

    /**
     * 整包重排宝宝展示顺序。{@code childIds} 的顺序就是新的 {@code sort_order}（从 1 起）。
     *
     * <p>先核对集合与本家庭活跃宝宝完全一致（不多不少、无重复），再逐条 CAS 写。
     * 不靠"先删全部再插回"——那会在中途留下一屏 sort_order 全 0 的中间态。
     *
     * @return false 表示集合不一致（前端拿到的列表已过期），调用方报 409
     */
    boolean reorderChildren(long familyId, List<Long> childIds, long now);

    /**
     * 宝宝进入待删除：写 {@code pending_delete_at} / {@code purge_at}，档案仍在家庭里可读。
     *
     * <p>CAS 在 {@code pending_delete_at IS NULL AND deleted_seq = 0} 上：
     * 重复点删除报 409，不能把已经开始的 7 天倒计时重新计时。
     *
     * @return false 表示档案已删或已经处于待删除
     */
    boolean requestChildDelete(long familyId, long childId, long requestedBy,
                               long now, long purgeAt);

    /** 撤销待删除：清掉三个字段。false 表示当前并不在待删除状态（并发撤销/已清理）。 */
    boolean cancelChildDelete(long familyId, long childId, long now);

    /**
     * 某宝宝是否待删除。在写路径上用：待删除的宝宝只读，任何编辑/绑定/发日记都先挡住。
     *
     * @return 待删除时返回快照的到期时间，否则为空
     */
    Optional<Long> findChildPendingPurgeAt(long childId);

    /** 这个家庭里有没有待删除的宝宝。整包重排用它挡住"把删除中的孩子一起拖动"。 */
    boolean hasPendingChild(long familyId);

    /** 到期可清理的宝宝（{@code purge_at <= now}）；后台任务分批取。 */
    record ChildPurgeCandidate(long familyId, long childId) {
    }

    List<ChildPurgeCandidate> findChildDeleteDue(long now, int limit);

    /**
     * 到期后真正删除宝宝档案，并级联删除它的账号绑定与身份关系（02 §2.1 状态流转）。
     *
     * <p>CAS 同时要求 {@code pending_delete_at IS NOT NULL AND purge_at <= now}：
     * 创建者在这一刻撤销时影响 0 行，档案不会被"刚撤回到一半"的后台任务删掉。
     *
     * <p>三条语句必须在同一事务里（用例层负责）。分三次软的删除的原因不是性能，
     * 而是"档案没了、绑定还在"会让 {@code isChildBound} 返回 true，kid 邀请从此永远
     * 提示"该档案已被绑定"，且没有任何接口能解开。
     *
     * <p>不删 {@code diary}：申请时已经确认没有活跃日记，期间又禁止新增/恢复，
     * 剩下的只有回收站内容——那是用户主动删过的东西，不阻断清理。
     *
     * @return false 表示已被撤销或已被清理，调用方跳过即可
     */
    boolean purgePendingChild(long familyId, long childId, long deletedBy, long now);

    /** 该宝宝名下**活跃**日记数（{@code deleted_seq = 0}）。删除档案的前置校验。 */
    int countActiveDiariesOfChild(long childId);

    /**
     * 该宝宝被哪个账号绑定了。返回空表示没绑定。
     *
     * <p>用 userId 而不是 boolean：删除档案时要提示"删除后这个账号将看不到任何内容"，
     * 而详情页要区分"已绑定（有个孩子在看）"与"没绑定（纯档案）"。
     */
    Optional<Long> findBoundUserId(long childId);

    /**
     * 解绑：解除这个档案与它当前账号的绑定，并把那个 kid <b>请出家庭</b>。
     *
     * <p>为什么连带把成员也移出去：kid 加入这个家庭的全部意义就是"我是这个孩子"（02 §S7）。
     * 只解绑不移人，他会停在一个"进了家庭但什么都没有"的状态里——而这正是 S7 简化流程
     * 要消灭的中间态。要回来就重新邀请，跟第一次一样。
     *
     * <p>三步在同一事务里（用例层负责），顺序是<b>先绑定、再成员</b>：
     * 反过来的话，成员移出成功、绑定删除失败会留下"档案被一个已经不在家里的人绑着"，
     * 从此谁都绑不上（{@code ux_binding_child}）。
     *
     * @return false 表示这个档案没有绑定（并发下被别人先解了），调用方按 409 处理
     */
    boolean unbindChildAccount(long familyId, long childId, long operatorId, long now);

    /**
     * 一个宝宝的全部身份关系（含成员昵称与角色），owner 优先、再按加入顺序。
     *
     * <p>返回 {@link ChildRelationItem} 但 {@code mine} / {@code editable} 恒为 false：
     * 这两个字段取决于"谁在看"，让 SQL 算就得把当前登录人塞进查询参数，
     * 读操作从此带上鉴权副作用。用例层拿到行之后自己重建视图。
     */
    List<ChildRelationItem> listRelationsOfChild(long familyId, long childId);

    /**
     * 写/改一个成员对一个宝宝的称谓。{@code relation} 为 {@code null} 表示清除（显示"家庭成员"）。
     *
     * <p>先 UPDATE 活跃行、影响 0 行再 INSERT。不用 {@code REPLACE INTO}：那是"删一行再插一行"，
     * 会把自增 id 换掉，而 {@code created_at} / {@code created_by} 就再也回不到"谁先设的"。
     */
    void upsertRelation(long familyId, long memberId, long childId, String relation,
                        long createdBy, long now);
}
