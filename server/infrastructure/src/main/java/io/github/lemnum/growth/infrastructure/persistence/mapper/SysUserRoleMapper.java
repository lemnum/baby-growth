package io.github.lemnum.growth.infrastructure.persistence.mapper;

import io.github.lemnum.growth.infrastructure.persistence.entity.SysUserRole;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;

/** {@code sys_user_role} Mapper：本期只写入（注册时授 ROLE_NORMAL）。 */
public interface SysUserRoleMapper extends BaseMapper<SysUserRole> {
}
