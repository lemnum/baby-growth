package io.github.lemnum.growth.application.notification;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.lemnum.growth.application.port.NotificationRouter;
import io.github.lemnum.growth.application.port.NotificationSender;
import io.github.lemnum.growth.application.port.NotificationStore;
import io.github.lemnum.growth.application.port.NotificationStore.PendingVaccination;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 接种提醒的口径：只取明天、计划日两种派生方式、同宝宝多针合一条、开关关闭不投递。
 */
class VaccinationReminderNotifierTest {

    /** 东八区偏移，与线上 app.album.tz-offset-minutes 默认值一致。 */
    private static final int TZ_OFFSET_MINUTES = 480;
    /** 北京时间 2026-12-24 08:00；明天 = 2026-12-25。 */
    private static final Instant NOW = Instant.parse("2026-12-24T00:00:00Z");

    @Test
    @DisplayName("只推明天：绝对 planned_on 与生日+月龄派生同宝宝两针合成一条")
    void tomorrowDosesAggregatedPerChild() {
        StubStore store = new StubStore();
        store.members = List.of(1L, 2L);
        store.enabledUsers.add(1L); // 用户 2 没开开关
        store.bindings.put(1L, new NotificationStore.BindingRow(
                "openid-1", ClientContext.ClientPlatform.MINIAPP,
                ClientContext.AppEnv.PROD, "1.0.0"));
        store.rows = List.of(
                row(1L, 10L, 100L, "豆豆", "2026-06-25", "乙肝疫苗", 2, "2026-12-25", 0, null),
                // 生日 2026-06-25 + 6 个月 = 2026-12-25，与上一针同宝宝合并
                row(2L, 10L, 100L, "豆豆", "2026-06-25", "五联疫苗", 3, null, 0, 6),
                row(3L, 10L, 100L, "豆豆", "2026-06-25", "流脑疫苗", 1, "2026-12-26", 0, null));

        RecordingSender sender = new RecordingSender();
        int sent = newNotifier(store, sender).run();

        assertThat(sent).isEqualTo(1);
        assertThat(sender.requests).hasSize(1);
        NotificationSender.NotificationRequest req = sender.requests.get(0);
        assertThat(req.scene()).isEqualTo(NotificationScene.VACCINATION_REMINDER);
        assertThat(req.recipient()).isEqualTo("openid-1");
        assertThat(req.dedupeKey()).isEqualTo("vaccination_reminder:1:100:2026-12-25");
        assertThat(req.payload().get("childName")).isEqualTo("豆豆");
        assertThat(req.payload().get("vaccineNames")).contains("乙肝疫苗 第2剂", "五联疫苗 第3剂");
        assertThat(req.payload().get("doseDate")).isEqualTo("明天 12月25日");
        assertThat(req.payload().get("occurredAt")).isEqualTo("2026-12-25");
        assertThat(req.payload().get("focusId")).isEqualTo("1");
    }

    @Test
    @DisplayName("开关全部关闭：一封信都不发")
    void disabledSwitchSendsNothing() {
        StubStore store = new StubStore();
        store.members = List.of(1L);
        store.rows = List.of(row(1L, 10L, 100L, "豆豆", "2026-06-25", "乙肝疫苗", 2,
                "2026-12-25", 0, null));
        RecordingSender sender = new RecordingSender();

        assertThat(newNotifier(store, sender).run()).isZero();
        assertThat(sender.requests).isEmpty();
    }

    @Test
    @DisplayName("同一个家庭两个宝宝明天都要打：一人各收一条，幂等键按宝宝区分")
    void multipleChildrenGetSeparateDoses() {
        StubStore store = new StubStore();
        store.members = List.of(1L);
        store.enabledUsers.add(1L);
        store.bindings.put(1L, new NotificationStore.BindingRow(
                "openid-1", ClientContext.ClientPlatform.MINIAPP,
                ClientContext.AppEnv.PROD, "1.0.0"));
        store.rows = List.of(
                row(1L, 10L, 100L, "豆豆", "2026-06-25", "乙肝疫苗", 2, "2026-12-25", 0, null),
                row(2L, 10L, 101L, "果果", "2026-06-25", "五联疫苗", 3, "2026-12-25", 0, null));
        RecordingSender sender = new RecordingSender();

        assertThat(newNotifier(store, sender).run()).isEqualTo(2);
        assertThat(sender.requests)
                .extracting(NotificationSender.NotificationRequest::dedupeKey)
                .containsExactly("vaccination_reminder:1:100:2026-12-25",
                        "vaccination_reminder:1:101:2026-12-25");
    }

    private static VaccinationReminderNotifier newNotifier(NotificationStore store,
                                                           NotificationSender sender) {
        Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
        NotificationRouter router = new NotificationRouter() {
            @Override
            public NotificationSender sender(String channel) {
                return sender;
            }

            @Override
            public List<String> configuredChannels() {
                return List.of(NotificationSender.CHANNEL_MINIAPP);
            }
        };
        NotificationDeliveryService delivery = new NotificationDeliveryService(store, router, clock);
        return new VaccinationReminderNotifier(store, delivery, clock, TZ_OFFSET_MINUTES);
    }

    private static PendingVaccination row(long itemId, long familyId, long childId, String childName,
                                          String birthday, String vaccineName, int doseNo,
                                          String plannedOn, int offsetDays, Integer doseAgeMonth) {
        return new PendingVaccination(itemId, familyId, childId, childName, birthday,
                vaccineName, doseNo, 4, plannedOn, offsetDays, doseAgeMonth);
    }

    private static final class RecordingSender implements NotificationSender {
        final List<NotificationRequest> requests = new ArrayList<>();

        @Override
        public String channel() {
            return CHANNEL_MINIAPP;
        }

        @Override
        public Result send(NotificationRequest request) {
            requests.add(request);
            return Result.ok();
        }
    }

    /** 只实现接种提醒链路用到的几个方法，其余端口方法被调用就说明测试假设错了。 */
    private static final class StubStore implements NotificationStore {
        List<PendingVaccination> rows = List.of();
        List<Long> members = List.of();
        final java.util.Set<Long> enabledUsers = new java.util.HashSet<>();
        final java.util.Map<Long, BindingRow> bindings = new java.util.HashMap<>();

        @Override
        public List<PendingVaccination> pendingVaccinations() {
            return rows;
        }

        @Override
        public List<Long> activeFamilyMemberIds(long familyId, long excludeUserId) {
            return members;
        }

        @Override
        public boolean preferenceEnabled(long userId, NotificationScene scene, String channel) {
            return scene == NotificationScene.VACCINATION_REMINDER && enabledUsers.contains(userId);
        }

        @Override
        public BindingRow binding(long userId, String channel) {
            return bindings.get(userId);
        }

        @Override
        public boolean tryReserve(long userId, NotificationScene scene, String channel,
                                  String dedupeKey, ClientContext context, long now) {
            return true;
        }

        @Override
        public void logDelivery(DeliveryLog log) {
            // 记录成功投递即可，断言在 RecordingSender 上做
        }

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
        public Long digestWatermark() {
            throw new UnsupportedOperationException();
        }

        @Override
        public void setDigestWatermark(long value, long now) {
            throw new UnsupportedOperationException();
        }

        @Override
        public List<InteractionCount> interactionCountsSince(long since, long now) {
            throw new UnsupportedOperationException();
        }

        @Override
        public PublishedDiary diaryForNotification(long diaryId) {
            throw new UnsupportedOperationException();
        }
    }
}
