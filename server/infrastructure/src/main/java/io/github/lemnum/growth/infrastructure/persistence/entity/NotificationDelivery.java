package io.github.lemnum.growth.infrastructure.persistence.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

/** {@code notification_delivery}：发送日志 + 幂等坑位（dedupe_key 唯一索引）。 */
@TableName("notification_delivery")
public class NotificationDelivery {

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long userId;
    private Long familyId;
    private Long bizId;
    private String sceneKey;
    private String channel;
    private String dedupeKey;
    private String platform;
    private String env;
    private String clientVersion;
    private String resultCode;
    private String rawCode;
    private Long createdAt;

    protected NotificationDelivery() {
    }

    public NotificationDelivery(long userId, Long familyId, Long bizId, String sceneKey,
                                String channel, String dedupeKey, String platform, String env,
                                String clientVersion, String resultCode, String rawCode, long now) {
        this.userId = userId;
        this.familyId = familyId;
        this.bizId = bizId;
        this.sceneKey = sceneKey;
        this.channel = channel;
        this.dedupeKey = dedupeKey;
        this.platform = platform;
        this.env = env;
        this.clientVersion = clientVersion;
        this.resultCode = resultCode;
        this.rawCode = rawCode;
        this.createdAt = now;
    }
}
