package io.github.lemnum.growth.infrastructure.persistence.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

/**
 * {@code registration_invite_use} 邀请码使用记录。
 *
 * <p>可多次使用的码必须能查出"都谁进来了"：出问题时要能顺着码找到具体账号，
 * 而不是只有一个 {@code used_count} 数字。唯一索引 {@code (invite_id, user_id)}
 * 同时兜住"同一个人重复提交"。
 */
@TableName("registration_invite_use")
public class RegistrationInviteUse {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long inviteId;
    private Long userId;
    private Long usedAt;

    public Long getId() {
        return id;
    }

    protected RegistrationInviteUse() {
        // MyBatis / MP 需要
    }

    private RegistrationInviteUse(long inviteId, long userId, long usedAt) {
        this.inviteId = inviteId;
        this.userId = userId;
        this.usedAt = usedAt;
    }

    public static RegistrationInviteUse of(long inviteId, long userId, long usedAt) {
        return new RegistrationInviteUse(inviteId, userId, usedAt);
    }
}
