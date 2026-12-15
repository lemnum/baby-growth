package io.github.lemnum.growth.infrastructure.persistence.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

/** {@code notification_quota}：credit 型渠道的授权配额台账。 */
@TableName("notification_quota")
public class NotificationQuota {

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long userId;
    private String sceneKey;
    private String channel;
    private Integer remaining;
    private Integer grantedTotal;
    private Integer consumedTotal;
    private Long updatedAt;

    protected NotificationQuota() {
    }

    public NotificationQuota(long userId, String sceneKey, String channel, long now) {
        this.userId = userId;
        this.sceneKey = sceneKey;
        this.channel = channel;
        this.remaining = 0;
        this.grantedTotal = 0;
        this.consumedTotal = 0;
        this.updatedAt = now;
    }
}
