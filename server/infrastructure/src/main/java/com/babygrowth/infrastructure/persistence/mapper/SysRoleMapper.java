package com.babygrowth.infrastructure.persistence.mapper;

import org.apache.ibatis.annotations.Param;

/**
 * {@code sys_role} 只读 Mapper：本期不建角色，只按 code 取 id、数管理员人数。
 *
 * <p>没有继承 {@code BaseMapper}：没有单表 CRUD 需求，纯查询用 XML 更直白。
 */
public interface SysRoleMapper {

    Long findIdByCode(@Param("roleCode") String roleCode);

    /** 数"持有该系统角色且账号 active"的人数，用于"至少一个管理员"的硬约束。 */
    int countActiveUsersWithRole(@Param("roleCode") String roleCode);

    int countByUserAndRole(@Param("userId") long userId, @Param("roleCode") String roleCode);

    /** 找一个"持有该角色但没设过密码"的 active 账号，用于给老管理员补密码。 */
    Long findAdminLackingPassword(@Param("roleCode") String roleCode);
}
