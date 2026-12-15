package io.github.lemnum.growth.application.notification;

import io.github.lemnum.growth.application.port.NotificationRouter;
import io.github.lemnum.growth.application.port.NotificationSender;
import io.github.lemnum.growth.application.port.NotificationStore;
import java.time.Clock;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * 发送用例：占坑 → 扣配额 → 事务外投递 → 按结果坐实或回补。
 *
 * <p><b>网络 IO 绝不放在事务里</b>：SQLite 只有一个写锁，调微信的几百毫秒里如果事务没提交，
 * 整个站点的写全被堵住。所以流程是"先在事务内把坑位和配额落定，提交后再发 HTTP"。
 *
 * <p><b>回补必须同时删坑位</b>（{@link NotificationStore#refund}）：只还次数不删坑，
 * 下一轮重试会被判"已发过"直接跳过——次数没少、消息没到，是最难查的一种静默丢失。
 */
@Service
public class NotificationDeliveryService {

    private static final Logger log = LoggerFactory.getLogger(NotificationDeliveryService.class);

    private final NotificationStore store;
    private final NotificationRouter router;
    private final Clock clock;

    public NotificationDeliveryService(NotificationStore store, NotificationRouter router, Clock clock) {
        this.store = store;
        this.router = router;
        this.clock = clock;
    }

    /**
     * 对单个用户投递一条通知。
     *
     * @return true 表示成功发出；false 表示被开关/配额/绑定/配置挡下（都已记账，不阻塞其他接收人）
     */
    public boolean deliver(long userId, Long familyId, Long bizId, NotificationScene scene,
                           String recipient, Map<String, String> payload, ClientContext context,
                           String dedupeKey) {
        String channel = NotificationSender.CHANNEL_MINIAPP;
        NotificationSender sender = router.sender(channel);
        if (sender == null || recipient == null || recipient.isBlank()) {
            log.info("通知跳过：渠道未配置或接收人缺失 userId={} scene={}", userId, scene.key());
            return false;
        }

        long now = clock.millis();
        // 1) 事务内：占坑 + 扣配额（SQL CAS，重复 dedupeKey 直接 false）
        if (!store.tryReserve(userId, scene, channel, dedupeKey, context, now)) {
            return false;
        }

        // 2) 事务外：真正投递
        NotificationSender.Result result;
        try {
            result = sender.send(new NotificationSender.NotificationRequest(
                    userId, scene, recipient, payload, context, dedupeKey));
        } catch (RuntimeException ex) {
            log.warn("通知投递异常，按瞬态失败回补 userId={} scene={}", userId, scene.key(), ex);
            result = NotificationSender.Result.failed(
                    NotificationSender.Status.TRANSIENT, "EXCEPTION", ex.getMessage());
        }

        // 3) 按结果坐实或回补
        if (result.sent()) {
            store.logDelivery(new NotificationStore.DeliveryLog(userId, familyId, bizId, scene,
                    channel, dedupeKey, context, result.status().name(), result.rawCode(), now));
            return true;
        }
        if (needsRefund(result.status())) {
            store.refund(userId, scene, channel, dedupeKey, clock.millis());
        }
        store.logDelivery(new NotificationStore.DeliveryLog(userId, familyId, bizId, scene,
                channel, dedupeKey, context, result.status().name(), result.rawCode(), now));
        log.info("通知未送达 userId={} scene={} status={} raw={}",
                userId, scene.key(), result.status(), result.rawCode());
        return false;
    }

    private static boolean needsRefund(NotificationSender.Status status) {
        return status == NotificationSender.Status.NO_QUOTA
                || status == NotificationSender.Status.TRANSIENT;
    }
}
