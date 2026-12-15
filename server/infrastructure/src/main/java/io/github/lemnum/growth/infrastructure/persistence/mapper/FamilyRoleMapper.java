package io.github.lemnum.growth.infrastructure.persistence.mapper;

import io.github.lemnum.growth.application.model.Views.FamilyRolePermissionRow;
import io.github.lemnum.growth.application.model.Views.RolePermissionView;
import io.github.lemnum.growth.application.model.Views.RoleView;
import java.util.List;
import org.apache.ibatis.annotations.Param;

/**
 * {@code family_role} / {@code family_role_permission} 与两张模板表的读写。
 *
 * <p><b>不继承 {@code BaseMapper}</b>：这一域没有"运行期插一行"的场景。角色和权限都是建家庭时
 * 用 {@code INSERT ... SELECT} 从模板整份拷贝，之后只做整格 UPDATE。没有实体类，也就没有
 * MyBatis-Plus 的字段映射要维护。
 *
 * <p>读的是<b>快照</b>，不是模板：家庭建好之后，管理员改模板不会影响它。这是「不追溯」的唯一实现方式——
 * 若改成"没落行就读模板"，没改过的格子会跟着模板一起变，等于追溯（见 docs/12 §3.1.1）。
 */
public interface FamilyRoleMapper {

    /** 该家庭的角色清单，按 {@code sort_order}（配置页 Tab 直接照这个顺序渲染）。 */
    List<RoleView> findRoles(@Param("familyId") long familyId);

    /** 该家庭全部角色 × 权限格子，正常情况 3 角色 × 7 项 = 21 行。 */
    List<RolePermissionView> findRolePermissions(@Param("familyId") long familyId);

    /**
     * 一组家庭的格子（带 {@code family_id}）。
     *
     * <p>"我的家庭"列表要一次算出每个家庭的能力集，逐家调用 {@link #findRolePermissions}
     * 会变成 N 次往返——SQLite 是单写者、连接池大小 1，每个往返都是串行等待。
     */
    List<FamilyRolePermissionRow> findRolePermissionsOfFamilies(
            @Param("familyIds") List<Long> familyIds);

    /**
     * 单格读取。查不到返回 {@code null}——用包装类型而不是 {@code boolean}，
     * 因为"这一格没有行"与"这一格是关的"是两件事：前者是数据损坏，后者是用户的决定。
     */
    Boolean findRolePermission(@Param("familyId") long familyId,
                               @Param("roleCode") String roleCode,
                               @Param("permCode") String permCode);

    /**
     * 模板里的默认值。只在"家庭那一格被外力删掉"时被调用，属于异常兜底而不是正常路径——
     * 若把它当正常路径用，没改过的格子会跟着模板一起变，等于管理员改模板追溯了所有老家庭。
     */
    Boolean findTemplatePermission(@Param("roleCode") String roleCode,
                                   @Param("permCode") String permCode);

    /**
     * 整格替换。
     *
     * <p>只 UPDATE 不 UPSERT：21 行在建家庭时拷满，影响 0 行说明数据被外力删过，
     * 调用方据此报错。顺手补一行会把"数据被改坏"掩盖成看起来正常的状态。
     */
    int updateRolePermission(@Param("familyId") long familyId,
                             @Param("roleCode") String roleCode,
                             @Param("permCode") String permCode,
                             @Param("allow") boolean allow,
                             @Param("updatedBy") long updatedBy,
                             @Param("now") long now);

    /** 从模板拷角色清单，返回行数。模板为空时返回 0，调用方必须当异常处理。 */
    int copyRolesFromTemplate(@Param("familyId") long familyId,
                              @Param("now") long now,
                              @Param("operatorId") long operatorId);

    /** 从模板拷权限格子，返回行数。 */
    int copyPermissionsFromTemplate(@Param("familyId") long familyId,
                                    @Param("now") long now,
                                    @Param("operatorId") long operatorId);

    /** 模板里的权限行数，用来核对上面那次拷贝是不是拷全了。 */
    int countTemplatePermissions();

    // ------------------------------------------------------------ 模板（管理员）

    /** 模板角色清单，按 {@code sort_order}。管理端"默认角色"页直接照这个顺序渲染。 */
    List<RoleView> findTemplateRoles();

    /** 模板的全部格子，正常 3 × 7 = 21 行。 */
    List<RolePermissionView> findTemplatePermissions();

    /**
     * 改一格模板。
     *
     * <p>只 UPDATE 不 UPSERT，理由同 {@link #updateRolePermission}：模板行由迁移种下，
     * 影响 0 行说明有人删过，该报错而不是悄悄补一行。
     */
    int updateTemplatePermission(@Param("roleCode") String roleCode,
                                 @Param("permCode") String permCode,
                                 @Param("allow") boolean allow,
                                 @Param("updatedBy") long updatedBy,
                                 @Param("now") long now);
}
