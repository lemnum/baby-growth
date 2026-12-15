package io.github.lemnum.growth.infrastructure.persistence.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

/** {@code sys_user_role} 用户-角色。逻辑删除时 {@code deleted_seq} 写自身 id。 */
@TableName("sys_user_role")
public class SysUserRole {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long userId;
    private Long roleId;
    private Long grantedBy;
    private Long grantedAt;

    protected SysUserRole() {
        // MP 需要
    }

    private SysUserRole(Long userId, Long roleId, Long grantedAt) {
        this.userId = userId;
        this.roleId = roleId;
        this.grantedAt = grantedAt;
    }

    /** 系统授予（注册、启动初始化）：granted_by 为空。 */
    public static SysUserRole granted(long userId, long roleId, long now) {
        return new SysUserRole(userId, roleId, now);
    }
}
