package com.babygrowth.infrastructure.persistence.mapper;

import com.babygrowth.application.model.Views.MemberView;
import com.babygrowth.application.model.Views.MyFamilyView;
import com.babygrowth.infrastructure.persistence.entity.FamilyMember;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import java.util.List;
import org.apache.ibatis.annotations.Param;

/** {@code family_member} Mapper。 */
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
}
