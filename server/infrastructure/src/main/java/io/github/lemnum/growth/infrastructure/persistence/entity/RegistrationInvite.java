package io.github.lemnum.growth.infrastructure.persistence.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

/**
 * {@code registration_invite} 注册邀请（平台级）。
 *
 * <p><b>和 {@code family_invite} 不是一回事</b>：这张表回答"谁能成为用户"，
 * 那张表回答"谁能进这个家庭"。注册成功后是孤儿账号，入家走既有邀请流程。
 *
 * <p>{@code targetValue} 在 {@code channel=code} 时为 null——"不绑对象"正是它的语义。
 * {@code channel=phone|email} 时它是被绑定的手机号/邮箱，注册时必须验证该值。
 */
@TableName("registration_invite")
public class RegistrationInvite {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String code;
    private String channel;
    private String targetValue;
    private Integer maxUses;
    private Integer usedCount;
    private String status;
    private Long expireAt;
    private Long createdBy;
    private Long createdAt;
    private Long deletedSeq;
    private Long deletedAt;

    public Long getId() {
        return id;
    }

    protected RegistrationInvite() {
        // MyBatis / MP 需要
    }

    private RegistrationInvite(String code, String channel, String targetValue,
                               int maxUses, long expireAt, long createdBy, long now) {
        this.code = code;
        this.channel = channel;
        this.targetValue = targetValue;
        this.maxUses = maxUses;
        this.usedCount = 0;
        this.status = "pending";
        this.expireAt = expireAt;
        this.createdBy = createdBy;
        this.createdAt = now;
        this.deletedSeq = 0L;
    }

    public static RegistrationInvite of(String code, String channel, String targetValue,
                                        int maxUses, long expireAt, long createdBy, long now) {
        return new RegistrationInvite(code, channel, targetValue, maxUses, expireAt, createdBy, now);
    }
}
