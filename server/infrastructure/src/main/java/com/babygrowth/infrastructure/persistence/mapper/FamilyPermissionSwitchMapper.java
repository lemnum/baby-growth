package com.babygrowth.infrastructure.persistence.mapper;

import com.babygrowth.application.model.Views.SwitchView;
import com.babygrowth.infrastructure.persistence.entity.FamilyPermissionSwitch;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import java.util.List;
import org.apache.ibatis.annotations.Param;

/** {@code family_permission_switch} Mapper。 */
public interface FamilyPermissionSwitchMapper extends BaseMapper<FamilyPermissionSwitch> {

    SwitchView findSwitch(@Param("familyId") long familyId, @Param("permCode") String permCode);

    /** 该家庭全部开关。排序固定，前端整包渲染时顺序才不会跳。 */
    List<SwitchView> findSwitches(@Param("familyId") long familyId);

    /**
     * 整项替换。
     *
     * <p>只 UPDATE 不 INSERT：5 行在创建家庭时插满，缺行说明数据被外力删过。
     * 这时候悄悄补一行，会把"数据被改坏"掩盖成一个看起来正常的状态。
     * 影响 0 行由用例层当成异常处理。
     */
    int updateSwitch(@Param("familyId") long familyId, @Param("permCode") String permCode,
                     @Param("allowParent") boolean allowParent, @Param("allowKid") boolean allowKid,
                     @Param("updatedBy") long updatedBy, @Param("now") long now);
}
