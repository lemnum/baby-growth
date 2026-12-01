package com.babygrowth.infrastructure.persistence.mapper;

import com.babygrowth.application.model.Views.MemberView;
import com.babygrowth.infrastructure.persistence.entity.FamilyMember;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Param;

/** {@code family_member} Mapper。 */
public interface FamilyMemberMapper extends BaseMapper<FamilyMember> {

    /** 成员 + 家庭状态一次查全：家庭级鉴权每次请求都会调用，少一次往返就少一次锁竞争。 */
    MemberView findMemberWithFamily(@Param("familyId") long familyId, @Param("userId") long userId);

    /**
     * 自己创建的有效家庭数（配额用）。
     *
     * <p>只数 {@code role='owner'}：被邀请加入的家庭不占配额，否则"进了 3 个家庭"就等于"再也建不了家"。
     */
    int countOwnedByUser(@Param("userId") long userId);
}
