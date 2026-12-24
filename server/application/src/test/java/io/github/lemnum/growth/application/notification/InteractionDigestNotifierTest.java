package io.github.lemnum.growth.application.notification;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.lemnum.growth.application.port.NotificationRouter;
import io.github.lemnum.growth.application.port.NotificationSender;
import io.github.lemnum.growth.application.port.NotificationStore;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 互动汇总的边界：只统计"当天"、当天无新互动就不发、没有 openid 的用户不能卡住水位。
 */
class InteractionDigestNotifierTest {

    /** 东八区偏移，与线上 app.album.tz-offset-minutes 默认值一致 */
    private static final int TZ_OFFSET_MINUTES = 480;
    /** 北京时间 2026-12-15 20:00 */
    private static final Instant NOW = Instant.parse("2026-12-15T12:00:00Z");
    private static final long DAY_START = Instant.parse("2026-12-14T16:00:00Z").toEpochMilli();

    private static final NotificationRouter NO_SENDER = new NotificationRouter() {
        @Override
        public NotificationSender sender(String channel) {
            return null;
        }

        @Override
        public List<String> configuredChannels() {
            return List.of();
        }
    };

    @Test
    @DisplayName("当天没有新点赞评论：不发汇总，只推进水位")
    void noInteractionsTodayDoesNotSend() {
        StubStore store = new StubStore();
        // 昨天的水位不应把窗口拉到 24h 前，窗口下界必须是今天零点
        store.watermark = DAY_START - 12L * 3600 * 1000;
        store.counts = List.of();
        InteractionDigestNotifier notifier = newNotifier(store);

        int sent = notifier.run();

        assertThat(sent).isZero();
        assertThat(store.queriedSince).isEqualTo(DAY_START);
        assertThat(store.watermark).isEqualTo(NOW.toEpochMilli());
    }

    @Test
    @DisplayName("没有 openid 的互动作者直接跳过，水位照常推进")
    void missingBindingDoesNotBlockWatermark() {
        StubStore store = new StubStore();
        store.watermark = null;
        store.counts = List.of(new NotificationStore.InteractionCount(42L, 2, 1, 7L, "公园", 3L));
        store.preferenceEnabled = true;
        InteractionDigestNotifier notifier = newNotifier(store);

        int sent = notifier.run();

        assertThat(sent).isZero();
        assertThat(store.queriedSince).isEqualTo(DAY_START);
        assertThat(store.watermark).isEqualTo(NOW.toEpochMilli());
    }

    private static InteractionDigestNotifier newNotifier(NotificationStore store) {
        Clock clock = Clock.fixed(NOW, java.time.ZoneOffset.UTC);
        NotificationDeliveryService delivery = new NotificationDeliveryService(store, NO_SENDER, clock);
        return new InteractionDigestNotifier(store, delivery, clock, TZ_OFFSET_MINUTES);
    }

    /** 只实现聚合链路用到的几个方法，其余端口方法一旦被调用就说明测试假设错了。 */
    private static final class StubStore implements NotificationStore {
        Long watermark;
        List<InteractionCount> counts = new ArrayList<>();
        boolean preferenceEnabled;
        long queriedSince = -1;

        @Override
        public void setPreference(long userId, NotificationScene scene, String channel,
                                  boolean enabled, long now) {
            throw new UnsupportedOperationException();
        }

        @Override
        public List<PreferenceRow> preferences(long userId, String channel) {
            throw new UnsupportedOperationException();
        }

        @Override
        public int grant(long userId, NotificationScene scene, String channel, int max, long now) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean tryReserve(long userId, NotificationScene scene, String channel,
                                  String dedupeKey, ClientContext context, long now) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void refund(long userId, NotificationScene scene, String channel,
                           String dedupeKey, long now) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void touchBinding(long userId, String channel, String externalRef,
                                 ClientContext context, long now) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void markGrantedContext(long userId, String channel, ClientContext context, long now) {
            throw new UnsupportedOperationException();
        }

        @Override
        public BindingRow binding(long userId, String channel) {
            return null;
        }

        @Override
        public void logDelivery(DeliveryLog log) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Long digestWatermark() {
            return watermark;
        }

        @Override
        public void setDigestWatermark(long value, long now) {
            this.watermark = value;
        }

        @Override
        public List<Long> activeFamilyMemberIds(long familyId, long excludeUserId) {
            throw new UnsupportedOperationException();
        }

        @Override
        public List<InteractionCount> interactionCountsSince(long since, long now) {
            this.queriedSince = since;
            return counts;
        }

        @Override
        public boolean preferenceEnabled(long userId, NotificationScene scene, String channel) {
            return preferenceEnabled;
        }

        @Override
        public PublishedDiary diaryForNotification(long diaryId) {
            throw new UnsupportedOperationException();
        }

        @Override
        public List<PendingVaccination> pendingVaccinations() {
            throw new UnsupportedOperationException();
        }
    }
}
