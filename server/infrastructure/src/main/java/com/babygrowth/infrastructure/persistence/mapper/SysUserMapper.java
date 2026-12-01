package com.babygrowth.infrastructure.persistence.mapper;

import com.babygrowth.application.model.Views.UserView;
import com.babygrowth.infrastructure.persistence.entity.SysUser;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Param;

/**
 * {@code sys_user} Mapper。
 *
 * <p>写走 {@link BaseMapper}，读一律走 XML：读必须带 {@code deleted_seq = 0}，
 * 而这套表用「删除时写自身 id」的逻辑删除，MyBatis-Plus 的全局逻辑删除只能填固定值，
 * 表达不了，所以不用 {@code @TableLogic}，改成显式 SQL。
 */
public interface SysUserMapper extends BaseMapper<SysUser> {

    UserView findUser(@Param("id") long id);

    int countByUsername(@Param("username") String username);

    /** pending → active（管理员建号的用户首次验证码登录）。 */
    int activate(@Param("id") long id, @Param("now") long now);

    int touchLogin(@Param("id") long id, @Param("now") long now);
}
