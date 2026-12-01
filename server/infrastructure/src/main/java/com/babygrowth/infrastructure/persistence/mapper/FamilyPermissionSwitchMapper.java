package com.babygrowth.infrastructure.persistence.mapper;

import com.babygrowth.application.model.Views.SwitchView;
import com.babygrowth.infrastructure.persistence.entity.FamilyPermissionSwitch;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Param;

/** {@code family_permission_switch} Mapper。 */
public interface FamilyPermissionSwitchMapper extends BaseMapper<FamilyPermissionSwitch> {

    SwitchView findSwitch(@Param("familyId") long familyId, @Param("permCode") String permCode);
}
