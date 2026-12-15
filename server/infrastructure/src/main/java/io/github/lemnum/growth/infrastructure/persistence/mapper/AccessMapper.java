package io.github.lemnum.growth.infrastructure.persistence.mapper;

import java.util.List;
import org.apache.ibatis.annotations.Param;

/**
 * 系统级鉴权数据的只读 Mapper（{@code sys_user_role} / {@code sys_role} / {@code sys_role_permission}）。
 *
 * <p>三条查询都只返回原始码值，不在 SQL 里做判定：判定顺序属于业务语义，
 * 留在 {@code AccessPolicy} 里，改规则不用碰 SQL。
 *
 * <p>没有走 {@code GROUP_CONCAT} 把三条合成一条：合并后要在 Java 里拆字符串，
 * 省下的两次本地索引查找换一个易错的解析，不划算。
 */
public interface AccessMapper {

    /**
     * 该用户所有有效角色里 {@code is_super} 的最大值。
     *
     * <p>用 {@code MAX} 而不是 {@code EXISTS}：一个人理论上可以同时挂多个角色，
     * 只要其中一个带超管标识就该放行。没有任何角色时返回 {@code null}，由调用方当 false。
     */
    Integer findSuperFlag(@Param("userId") long userId);

    List<String> findRoleCodes(@Param("userId") long userId);

    /** 该用户通过全部有效角色累积到的权限码（去重）。 */
    List<String> findPermCodes(@Param("userId") long userId);
}
