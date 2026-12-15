package io.github.lemnum.growth.application.port;

import io.github.lemnum.growth.application.model.Views.RolePermissionView;
import io.github.lemnum.growth.application.model.Views.RoleView;
import java.util.List;

/**
 * {@code family_role_template} / {@code family_role_template_permission} 的读写口。
 *
 * <p>单独开一个 port 而不是塞进 {@link FamilyStore}：这一域<b>没有 family_id</b>。
 * 一旦允许把"全家桶"的 Store 顺手拿来改模板，"改某一个家庭的配置"和"改所有人的默认值"
 * 就会变成同一行代码的两个参数之差，而它们的影响面差着三个数量级。
 *
 * <p>写操作只覆盖"改某一格 allow"。模板角色本身不提供增删：角色清单是产品约定的四个
 * （含创建者），加一个角色要连带改前端 Tab、文案、邀请页的预设角色下拉，不是一次配置能解决的
 * 事，所以入口不开。
 */
public interface RoleTemplateStore {

    /** 模板角色，按 {@code sort_order}。 */
    List<RoleView> listRoles();

    /** 模板的全部格子（正常 3 角色 × 7 项 = 21 行）。 */
    List<RolePermissionView> listPermissions();

    /**
     * 改一格。影响 0 行说明"这个角色 × 权限组合在模板里不存在"，调用方据此报 400，
     * 而不是当成"改成功了"——静默成功会让配置页显示一个库里没有的勾。
     */
    int updatePermission(String roleCode, String permCode, boolean allow, long operatorId, long now);
}
