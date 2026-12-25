package io.github.lemnum.growth.application.notification;

import io.github.lemnum.growth.application.port.NotificationSender;
import io.github.lemnum.growth.application.port.NotificationStore;
import io.github.lemnum.growth.common.business.notification.DigestWindow;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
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
    /** 与日记/相册同一项本地时区配置：Clock 是 UTC，"当天"必须按本地零点切 */
    private final int tzOffsetMinutes;
    private final ZoneOffset zoneOffset;

    public InteractionDigestNotifier(NotificationStore store, NotificationDeliveryService delivery,
                                     Clock clock,
                                     @Value("${app.album.tz-offset-minutes:480}") int tzOffsetMinutes) {
        if (tzOffsetMinutes < -18 * 60 || tzOffsetMinutes > 18 * 60) {
            throw new IllegalArgumentException(
                    "app.album.tz-offset-minutes 超出 ±18 小时：" + tzOffsetMinutes);
        }
        this.store = store;
        this.delivery = delivery;
        this.clock = clock;
        this.tzOffsetMinutes = tzOffsetMinutes;
        this.zoneOffset = ZoneOffset.ofTotalSeconds(tzOffsetMinutes * 60);
    }

    /**
     * @return 成功投递的条数；所有互动为空时推进水位并返回 0。
     *
     * <p>窗口以"当天零点"为下界：汇总只统计今天新增的赞和评论，
     * 昨天 20:00 之后产生、但属于昨天的互动不会混进今天的汇总；
     * 今天没有任何新互动时直接返回，不发消息。
     */
    public int run() {
        long now = clock.millis();
        long dayStart = DigestWindow.dayStartMillis(now, tzOffsetMinutes);
        Long watermark = store.digestWatermark();
        // 水位只在"同一天内已经跑过"时才有意义；跨天一律回到零点，避免把昨天的互动带进来
        long since = DigestWindow.effectiveSince(watermark, dayStart);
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
            // 没有 openid 是"这个用户还没授权 / 没登录过小程序"，重试也不会凭空变出来；
            // 跳过而不是卡住全局水位，否则昨天的旧互动会被反复捞出来、所有人一起跟着重发
            if (binding == null || binding.externalRef() == null || binding.externalRef().isBlank()) {
                log.info("互动汇总跳过：接收人无 openid userId={}", userId);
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
                    Instant.ofEpochMilli(now), zoneOffset).format(TIME_FMT));
            // 点击卡片跳示例日记详情页（聚合多条时跳采样到的那一篇）；缺定位参数时适配器不填 page、落首页
            if (row.sampleDiaryId() != null && row.sampleFamilyId() != null) {
                payload.put("familyId", String.valueOf(row.sampleFamilyId()));
                payload.put("diaryId", String.valueOf(row.sampleDiaryId()));
            }

            // 每人每天最多一条：按"当天零点"做幂等键，同日重跑不会重复打扰
            String dedupeKey = DigestWindow.dedupeKey(userId, dayStart);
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
