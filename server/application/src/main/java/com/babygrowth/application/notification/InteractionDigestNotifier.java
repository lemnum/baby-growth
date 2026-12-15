package com.babygrowth.application.notification;

import com.babygrowth.application.port.NotificationSender;
import com.babygrowth.application.port.NotificationStore;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * 链路 B：点赞 / 评论每晚聚合一条推给日记作者。
 *
 * <p>水位只在<b>全部成功</b>后推进；有一个用户发送失败就停在旧水位，
 * 下一轮重来（配额在发送前扣、失败回补，所以重试不会白花次数或重复打扰）。
 * 注意水位是全局的，因此失败会拖住所有人的这一轮——这是刻意选择：
 * 宁可全体晚一点收到，也不要拆成多份游标让"谁收到了谁没收到"变成一笔糊涂账。
 */
@Service
public class InteractionDigestNotifier {

    private static final Logger log = LoggerFactory.getLogger(InteractionDigestNotifier.class);
    private static final DateTimeFormatter TIME_FMT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final NotificationStore store;
    private final NotificationDeliveryService delivery;
    private final Clock clock;

    public InteractionDigestNotifier(NotificationStore store, NotificationDeliveryService delivery,
                                     Clock clock) {
        this.store = store;
        this.delivery = delivery;
        this.clock = clock;
    }

    /** @return 成功投递的条数；所有互动为空时推进水位并返回 0。 */
    public int run() {
        long now = clock.millis();
        Long watermark = store.digestWatermark();
        long since = watermark == null ? now - 24L * 3600 * 1000 : watermark;
        // 水位默认回溯 24h，避免首次启用时把历史互动全推一遍
        List<NotificationStore.InteractionCount> counts = store.interactionCountsSince(since, now);
        if (counts.isEmpty()) {
            store.setDigestWatermark(now, now);
            return 0;
        }

        String channel = NotificationSender.CHANNEL_MINIAPP;
        int sent = 0;
        boolean allOk = true;
        for (NotificationStore.InteractionCount row : counts) {
            long userId = row.authorUserId();
            if (!store.preferenceEnabled(userId, NotificationScene.INTERACTION_DIGEST, channel)) {
                continue;
            }
            NotificationStore.BindingRow binding = store.binding(userId, channel);
            if (binding == null || binding.externalRef() == null || binding.externalRef().isBlank()) {
                allOk = false;
                continue;
            }
            ClientContext context = new ClientContext(binding.platform(), binding.env(), binding.version());
            if (binding.platform() == null || binding.env() == null) {
                context = ClientContext.fallback();
            }

            Map<String, String> payload = new HashMap<>();
            // 对应模板「聊天消息通知」：通知类型 / 消息条数 / 消息来自 / 消息时间
            payload.put("kind", "日记互动通知");
            payload.put("count", truncate(row.total() + "条新互动", 20));
            String detail = row.sampleDiaryTitle() == null ? "日记互动" : "《" + row.sampleDiaryTitle() + "》等";
            payload.put("detail", truncate(detail, 20));
            payload.put("occurredAt", LocalDateTime.ofInstant(
                    Instant.ofEpochMilli(now), ZoneId.systemDefault()).format(TIME_FMT));

            String dedupeKey = "interaction_digest:" + userId + ":" + since;
            if (delivery.deliver(userId, null, row.sampleDiaryId(), NotificationScene.INTERACTION_DIGEST,
                    binding.externalRef(), payload, context, dedupeKey)) {
                sent++;
            } else {
                allOk = false;
            }
        }
        if (allOk) {
            store.setDigestWatermark(now, now);
        } else {
            log.warn("互动汇总部分失败，水位停在 {} 下一轮重试", since);
        }
        return sent;
    }

    private static String truncate(String s, int max) {
        if (s == null) {
            return "";
        }
        String oneLine = s.replaceAll("[\\r\\n\\t]", " ").trim();
        return oneLine.length() <= max ? oneLine : oneLine.substring(0, max);
    }
}
