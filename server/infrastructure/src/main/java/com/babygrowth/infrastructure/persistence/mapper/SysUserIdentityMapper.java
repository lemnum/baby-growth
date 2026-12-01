package com.babygrowth.infrastructure.persistence.mapper;

import com.babygrowth.application.model.Views.IdentityView;
import com.babygrowth.infrastructure.persistence.entity.SysUserIdentity;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Param;

/** {@code sys_user_identity} Mapper。 */
public interface SysUserIdentityMapper extends BaseMapper<SysUserIdentity> {

    IdentityView findIdentity(@Param("provider") String provider, @Param("identifier") String identifier);

    IdentityView findByUserAndProvider(@Param("userId") long userId, @Param("provider") String provider);
}
