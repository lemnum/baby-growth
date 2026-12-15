package io.github.lemnum.growth.infrastructure.persistence.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

/** {@code notification_preference}：用户通知开关。 */
@TableName("notification_preference")
public class NotificationPreference {

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long userId;
    private String sceneKey;
    private String channel;
    private Integer enabled;
    private Long createdAt;
    private Long updatedAt;

    @TableField("deleted_seq")
    private Long deletedSeq;

    protected NotificationPreference() {
    }

    public NotificationPreference(long userId, String sceneKey, String channel,
                                  boolean enabled, long now) {
        this.userId = userId;
        this.sceneKey = sceneKey;
        this.channel = channel;
        this.enabled = enabled ? 1 : 0;
        this.createdAt = now;
        this.updatedAt = now;
        this.deletedSeq = 0L;
    }
}
