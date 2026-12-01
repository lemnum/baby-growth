package com.babygrowth.infrastructure.persistence.mapper;

import com.babygrowth.infrastructure.persistence.entity.Family;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Param;

/** {@code family} Mapper。 */
public interface FamilyMapper extends BaseMapper<Family> {

    /** 建家庭后回填 owner_member_id：两者循环引用，只能先插后改，同一事务内完成。 */
    int updateOwnerMember(@Param("familyId") long familyId, @Param("memberId") long memberId);
}
