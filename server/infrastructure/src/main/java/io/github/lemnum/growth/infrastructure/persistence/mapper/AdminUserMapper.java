package io.github.lemnum.growth.infrastructure.persistence.mapper;

import io.github.lemnum.growth.application.model.Views.AdminUserFamily;
import io.github.lemnum.growth.application.model.Views.AdminUserRow;
import io.github.lemnum.growth.application.model.Views.AdminOverviewView;
import io.github.lemnum.growth.infrastructure.persistence.entity.AdminUserDetailData;
import java.util.List;
import org.apache.ibatis.annotations.Param;

/**
 * 管理端用户查询。
 *
 * <p>全部读操作都显式写 {@code deleted_seq = 0}，与 {@code SysUserMapper} 同一套理由：
 * 这套表的逻辑删除写的是"自身 id"，MyBatis-Plus 的全局逻辑删除表达不了。
 *
 * <p>{@code is_admin} / {@code admin_total} / {@code is_self} 在 SQL 里算。放 SQL 不是为了省代码，
 * 而是为了让"列表 20 行只查一次管理员总数"成立——每行单独判断就是 20 次往返。
 */
public interface AdminUserMapper {

    AdminOverviewView overview(@Param("sinceToday") long sinceToday);

    List<AdminUserRow> list(@Param("keyword") String keyword, @Param("status") String status,
                            @Param("offset") int offset, @Param("limit") int limit,
                            @Param("viewerId") long viewerId);

    long count(@Param("keyword") String keyword, @Param("status") String status);

    AdminUserDetailData find(@Param("userId") long userId, @Param("viewerId") long viewerId);

    List<String> findRoleCodes(@Param("userId") long userId);

    List<AdminUserFamily> findFamilies(@Param("userId") long userId);

    String findStatus(@Param("userId") long userId);

    String findUsername(@Param("userId") long userId);

    int updateStatus(@Param("userId") long userId, @Param("status") String status, @Param("now") long now);

    /** 软删该账号全部有效角色行（{@code deleted_seq + 1}）。 */
    int clearRoles(@Param("userId") long userId, @Param("now") long now);

    int insertRole(@Param("userId") long userId, @Param("roleId") long roleId,
                   @Param("operatorId") long operatorId, @Param("now") long now);

    Long findRoleId(@Param("roleCode") String roleCode);

    List<String> allRoleCodes();

    long countActiveAdmins();

    int countRole(@Param("userId") long userId, @Param("roleCode") String roleCode);
}
