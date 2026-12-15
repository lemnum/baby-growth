package io.github.lemnum.growth.infrastructure.persistence.mapper;

import io.github.lemnum.growth.application.model.Views.ChildRelationItem;
import io.github.lemnum.growth.application.model.Views.MemberRelation;
import io.github.lemnum.growth.application.model.Views.MemberRow;
import io.github.lemnum.growth.application.model.Views.MemberView;
import io.github.lemnum.growth.application.model.Views.MyFamilyView;
import io.github.lemnum.growth.infrastructure.persistence.entity.FamilyMember;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import java.util.List;
import org.apache.ibatis.annotations.Param;

/** {@code family_member} Mapper（也覆盖成员相关的两张附表：绑定与身份关系）。 */
public interface FamilyMemberMapper extends BaseMapper<FamilyMember> {

    /** 成员 + 家庭状态一次查全：家庭级鉴权每次请求都会调用，少一次往返就少一次锁竞争。 */
    MemberView findMemberWithFamily(@Param("familyId") long familyId, @Param("userId") long userId);

    /**
     * 「我的家庭」：一条 SQL 取全我所在的家庭 + 我的角色 + 家庭状态。
     *
     * <p>必须包含 {@code status='frozen'}（07 §2.2）：冷静期内的家庭仍要对成员可见，
     * 否则用户会以为家庭凭空消失。{@code purging} 不返回——那已经在清理了。
     */
    List<MyFamilyView> findMyFamilies(@Param("userId") long userId);

    /**
     * 自己创建的有效家庭数（配额用）。
     *
     * <p>只数 {@code owner_member_id = m.id}：被邀请加入的家庭不占配额，否则"进了 3 个家庭"就等于"再也建不了家"。
     */
    int countOwnedByUser(@Param("userId") long userId);

    /**
     * 实时有效成员数。
     *
     * <p>满员判断只用这个，不读 {@code family.member_count}：那个字段是"为了少一次子查询"
     * 而存在的冗余，任何一次漏更新都会让"人数上限"这个硬约束失效。
     */
    int countActive(@Param("familyId") long familyId);

    // ------------------------------------------------------------------ 成员列表 / 移除

    /** 成员列表（active），owner 优先。关系不在这一条里查，见 {@link #findRelations}。 */
    List<MemberRow> findMembers(@Param("familyId") long familyId);

    /**
     * 批量取"成员 × 宝宝"的身份关系。
     *
     * <p>一次取全而不是在循环里查：成员数上限 20，逐个查就是 20 次串行往返
     * （SQLite 单连接，往返即排队）。
     */
    List<MemberRelation> findRelations(@Param("memberIds") List<Long> memberIds);

    /**
     * 成员离开（被移除 / 主动退出）。
     *
     * <p>CAS 只认 {@code status='active'}：两个端同时点"移除"时，第二次影响 0 行，
     * 用例层据此返回 409 而不是静默成功——静默成功会让两个人以为都删掉了。
     */
    int markLeft(@Param("familyId") long familyId, @Param("memberId") long memberId,
                 @Param("status") String status, @Param("exitReason") String exitReason,
                 @Param("now") long now);

    // ------------------------------------------------------------------ 小孩账号绑定

    int countChildBound(@Param("childId") long childId);

    /**
     * 这个宝宝被哪个账号绑了。没绑返回 null。
     *
     * <p>按 {@code child_id} 查、不限家庭：绑定表的 {@code family_id} 是冗余列，
     * 而 {@code ux_binding_child(child_id, deleted_seq)} 保证一个档案最多一条活跃绑定。
     */
    Long findBoundUserId(@Param("childId") long childId);

    int countUserBoundChild(@Param("familyId") long familyId, @Param("userId") long userId);

    int insertBinding(@Param("familyId") long familyId, @Param("childId") long childId,
                      @Param("userId") long userId, @Param("boundBy") long boundBy,
                      @Param("now") long now);

    int insertRelation(@Param("familyId") long familyId, @Param("memberId") long memberId,
                       @Param("childId") long childId, @Param("relation") String relation,
                       @Param("createdBy") long createdBy, @Param("now") long now);

    /**
     * 改一条已有称谓。{@code relation} 传 null 表示清空（显示"家庭成员"）。
     *
     * <p>与 {@link #insertRelation} 组成 upsert，顺序不能反：先 UPDATE 命中就结束，
     * 影响 0 行才 INSERT。用 {@code REPLACE INTO} 会把自增 id 换掉，
     * {@code created_at} / {@code created_by} 也就丢了"谁先设的这条"。
     *
     * @return 0 表示这个成员对这个宝宝还没有关系行，调用方应改走 INSERT
     */
    int updateRelation(@Param("memberId") long memberId, @Param("childId") long childId,
                       @Param("relation") String relation, @Param("now") long now);

    /** 一个宝宝的全部称谓（含成员昵称与角色），owner 优先、再按加入顺序。 */
    List<ChildRelationItem> findRelationsOfChild(@Param("familyId") long familyId,
                                                 @Param("childId") long childId);

    /**
     * 删除宝宝档案时的级联：绑定与关系都逻辑删除。
     *
     * <p>不做"先查再删"：这两个表数据量极小，一条 UPDATE 覆盖全部匹配行更省事，
     * 也不会漏掉"上次删除留下半截"的历史行。
     */
    int softDeleteBindingsOfChild(@Param("childId") long childId, @Param("now") long now);

    /**
     * 解除"某个账号绑在某个档案上"这一条（解绑）。
     *
     * <p>三个条件全带上：家庭、档案、账号。只按 {@code childId} 删是"删档"的写法，
     * 拿它来做解绑会在数据漂移时替另一条绑定收尸。
     */
    int softDeleteBinding(@Param("familyId") long familyId, @Param("childId") long childId,
                          @Param("userId") long userId, @Param("now") long now);

    /** 某人在这个家庭的 active 成员行 id；没有返回 null（解绑时用来把 kid 请出家庭）。 */
    Long findActiveMemberId(@Param("familyId") long familyId, @Param("userId") long userId);

    int softDeleteRelationsOfChild(@Param("childId") long childId, @Param("now") long now);

    // ------------------------------------------------------------------ 转让创建者

    /**
     * 转让创建者：CAS 只认"我这个成员行仍是 owner_member_id"。
     *
     * <p>原来分两步（先降原 owner 的 role、再升目标），因为 {@code ux_member_owner} 不许
     * 中途出现两个 owner。owner 移出 role 之后没有这个约束，一步就够，5009 那种
     * "降了但没升上"的中间态从结构上消失。
     *
     * @return 0 表示我已经不是创建者了（并发转让），调用方报 409
     */
    int transferOwnerTo(@Param("familyId") long familyId,
                        @Param("fromMemberId") long fromMemberId,
                        @Param("toMemberId") long toMemberId,
                        @Param("now") long now);

    /**
     * 改成员角色。只认 active；角色合法性由用例层按本家庭 {@code family_role} 校验。
     *
     * @return 0 表示成员已离开这个家庭
     */
    int updateMemberRole(@Param("familyId") long familyId,
                         @Param("memberId") long memberId,
                         @Param("roleCode") String roleCode);

    /**
     * 写成员备注（创建者私有）。
     *
     * <p>{@code remark} 传 null 表示清空。只改 {@code remark} 一列，不碰角色与状态：
     * 备注是"我怎么称呼他"，不是"他在这个家里是什么"。
     *
     * @return 0 表示成员已离开这个家庭，用例层据此返回 4008 而不是静默成功
     */
    int updateMemberRemark(@Param("familyId") long familyId,
                           @Param("memberId") long memberId,
                           @Param("remark") String remark);
}
