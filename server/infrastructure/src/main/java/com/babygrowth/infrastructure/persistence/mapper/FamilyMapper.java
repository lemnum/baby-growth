package com.babygrowth.infrastructure.persistence.mapper;

import com.babygrowth.application.model.Views.FamilyCapacity;
import com.babygrowth.infrastructure.persistence.entity.Family;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Param;

/** {@code family} Mapper。 */
public interface FamilyMapper extends BaseMapper<Family> {

    /** 建家庭后回填 owner_member_id：两者循环引用，只能先插后改，同一事务内完成。 */
    int updateOwnerMember(@Param("familyId") long familyId, @Param("memberId") long memberId);

    /** 人数与上限的一次快照。真正兜底靠 {@link #reserveSeat} 的 CAS。 */
    FamilyCapacity findCapacity(@Param("familyId") long familyId);

    /**
     * 把 {@code member_count} 重算成实时值。
     *
     * <p>不用 {@code -1}：加入/移除/退出分布在三个用例里，任何一处漏调都会留下永久漂移，
     * 而这个字段是"是否满员"的判断依据。一条重算 SQL 比修漂移便宜。
     */
    int recountMembers(@Param("familyId") long familyId, @Param("now") long now);
}
