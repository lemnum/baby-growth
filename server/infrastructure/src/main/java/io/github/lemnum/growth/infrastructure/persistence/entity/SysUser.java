package io.github.lemnum.growth.infrastructure.persistence.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

/**
 * {@code sys_user} 账户主体。
 *
 * <p>只有字段没有 getter/setter：写入不需要，读取一律走 XML 里显式定义的查询（返回
 * {@code Views} 里的 record），避免 MyBatis 隐式映射把 {@code deleted_seq != 0} 的行也带出来。
 *
 * <p>字段声明为非 final：MyBatis 的 Reflector 会为无 getter/setter 的字段补
 * {@code GetFieldInvoker}/{@code SetFieldInvoker}，自增主键回填（{@code setValue("id")}）依赖后者。
 */
@TableName("sys_user")
public class SysUser {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String username;
    private String nickname;
    private String status;
    private String registerSource;
    private String registerScene;
    private Integer usernameChangeCount;
    private Long registeredAt;
    private Long activatedAt;
    private Long lastLoginAt;

    /** 自增主键：插入后由 MyBatis-Plus 回填，用例层用它串后续写入。 */
    public Long getId() {
        return id;
    }

    protected SysUser() {
        // MyBatis / MP 需要
    }

    private SysUser(String username, String status, String registerSource, Long registeredAt) {
        this.username = username;
        this.nickname = "";
        this.status = status;
        this.registerSource = registerSource;
        this.usernameChangeCount = 0;
        this.registeredAt = registeredAt;
    }

    /** 通用工厂：状态与来源由用例层决定（自助注册 active、管理员建号 pending）。 */
    public static SysUser of(String username, String status, String registerSource, long now) {
        return new SysUser(username, status, registerSource, now);
    }

    /** 自助注册：建号即 active（验证码已验证）。 */
    public static SysUser selfRegistered(String username, long now) {
        SysUser user = new SysUser(username, "active", "self", now);
        user.activatedAt = now;
        return user;
    }

    /** 管理员建号：pending，首次验证码登录自动激活。 */
    public static SysUser adminCreated(String username, long now) {
        return new SysUser(username, "pending", "admin", now);
    }
}
