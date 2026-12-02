package com.babygrowth.infrastructure.persistence.mapper;

import com.babygrowth.application.model.Views.MemberRelation;
import com.babygrowth.application.model.Views.MemberRow;
import com.babygrowth.application.model.Views.MemberView;
import com.babygrowth.application.model.Views.MyFamilyView;
import com.babygrowth.infrastructure.persistence.entity.FamilyMember;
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
     * <p>只数 {@code role='owner'}：被邀请加入的家庭不占配额，否则"进了 3 个家庭"就等于"再也建不了家"。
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

    int countUserBoundChild(@Param("familyId") long familyId, @Param("userId") long userId);

    int insertBinding(@Param("familyId") long familyId, @Param("childId") long childId,
                      @Param("userId") long userId, @Param("boundBy") long boundBy,
                      @Param("now") long now);

    int insertRelation(@Param("familyId") long familyId, @Param("memberId") long memberId,
                       @Param("childId") long childId, @Param("relation") String relation,
                       @Param("createdBy") long createdBy, @Param("now") long now);

    // ------------------------------------------------------------------ 转让创建者

    /**
     * 原 owner 降为 parent。<b>必须在 {@link #promoteToOwner} 之前执行。</b>
     *
     * <p>{@code ux_member_owner} 是"每家庭最多 1 个 active owner"的部分唯一索引，
     * 先升会中途撞上两个 owner；SQLite 不支持 deferred unique，只能靠语句顺序规避。
     *
     * @return 0 表示这个成员已经不是 owner 了（并发转让），调用方必须回滚
     */
    int demoteOwner(@Param("familyId") long familyId, @Param("memberId") long memberId);

    /**
     * 目标成员升为 owner。CAS 在 {@code role='parent' AND status='active'} 上。
     *
     * @return 0 表示角色已变（被移除/被降级），调用方必须回滚，否则会留下一个没有 owner 的家庭
     */
    int promoteToOwner(@Param("familyId") long familyId, @Param("memberId") long memberId);
}
