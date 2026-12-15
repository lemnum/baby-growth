package io.github.lemnum.growth.infrastructure.persistence.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

/**
 * {@code sys_user_identity} 登录凭证（一人多通道）。
 *
 * <p>{@code identifier} 的拼法按 provider 区分：{@code miniapp} 拼 {@code appid_}（多小程序 openid 会撞），
 * {@code wechat_union} 存 unionid 原值（拼了就失去跨应用识别）。详见 08 §2.2。
 */
@TableName("sys_user_identity")
public class SysUserIdentity {

    public static final String PROVIDER_MINIAPP = "miniapp";
    public static final String PROVIDER_WECHAT_UNION = "wechat_union";
    public static final String PROVIDER_PHONE = "phone";

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long userId;
    private String provider;
    private String identifier;
    private Integer allowLogin;
    private Integer verified;
    private Long verifiedAt;
    private Long lastLoginAt;
    private Long createdAt;

    protected SysUserIdentity() {
        // MP 需要
    }

    private SysUserIdentity(Long userId, String provider, String identifier,
                            int allowLogin, int verified, Long createdAt) {
        this.userId = userId;
        this.provider = provider;
        this.identifier = identifier;
        this.allowLogin = allowLogin;
        this.verified = verified;
        this.createdAt = createdAt;
        this.verifiedAt = verified == 1 ? createdAt : null;
    }

    /** 通用工厂：identifier 已按 provider 规则拼好（miniapp 已拼 appid）。 */
    public static SysUserIdentity of(long userId, String provider, String identifier,
                                     boolean allowLogin, long now) {
        return new SysUserIdentity(userId, provider, identifier, allowLogin ? 1 : 0,
                allowLogin ? 1 : 0, now);
    }

    public static SysUserIdentity miniapp(long userId, String appid, String openid, long now) {
        return new SysUserIdentity(userId, PROVIDER_MINIAPP, appid + "_" + openid, 1, 1, now);
    }

    public static SysUserIdentity union(long userId, String unionid, long now) {
        return new SysUserIdentity(userId, PROVIDER_WECHAT_UNION, unionid, 1, 1, now);
    }

    public static SysUserIdentity phone(long userId, String phone, long now) {
        return new SysUserIdentity(userId, PROVIDER_PHONE, phone, 1, 1, now);
    }

    /** 邮箱只作资料与邀请匹配键，默认不允许登录。 */
    public static SysUserIdentity email(long userId, String email, long now) {
        return new SysUserIdentity(userId, "email", email, 0, 0, now);
    }
}
