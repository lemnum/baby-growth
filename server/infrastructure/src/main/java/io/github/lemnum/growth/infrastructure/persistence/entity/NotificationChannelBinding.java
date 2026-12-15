package io.github.lemnum.growth.infrastructure.persistence.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

/** {@code notification_channel_binding}：接收人外部标识 + 最近活跃客户端上下文。 */
@TableName("notification_channel_binding")
public class NotificationChannelBinding {

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long userId;
    private String channel;
    private String externalRef;
    private String grantedEnv;
    private String grantedPlatform;
    private String lastPlatform;
    private String lastActiveEnv;
    private String lastVersion;
    private Long lastActiveAt;
    private Long updatedAt;
    private Long deletedSeq;

    protected NotificationChannelBinding() {
    }

    public NotificationChannelBinding(long userId, String channel, String externalRef,
                                      String platform, String env, String version, long now) {
        this.userId = userId;
        this.channel = channel;
        this.externalRef = externalRef;
        this.lastPlatform = platform;
        this.lastActiveEnv = env;
        this.lastVersion = version;
        this.lastActiveAt = now;
        this.updatedAt = now;
        this.deletedSeq = 0L;
    }
}
