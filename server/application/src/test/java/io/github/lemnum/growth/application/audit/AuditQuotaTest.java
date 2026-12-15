package io.github.lemnum.growth.application.audit;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 配额的边界：什么时候开始"不送审"、什么时候重置、什么时候根本不限。
 *
 * <p>这里全部是纯逻辑，不起容器。配额拦的是"钱"，所以它的边界值值得被固定下来——
 * 差一位的表现是"第 500 条就不再送审"或"永远不拦"，两种都不会报错，只会体现在账单上。
 *
 * <p><b>注意语义</b>：返回 false 不等于"拒绝用户"，只等于"这次不调外部 API"。
 * 内容照常落库、停在待审。用断言把这一点钉住，防止哪天有人把它改回抛 429。
 */
class AuditQuotaTest {

    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    @Test
    @DisplayName("没到上限就扣减成功")
    void underLimitReserves() {
        AuditQuota quota = new AuditQuota(2, 1, Clock.systemUTC());

        assertThat(quota.tryReserve(1, 0)).isTrue();
        assertThat(quota.tryReserve(1, 1)).isTrue();
        assertThat(quota.usage()).containsExactly(2, 1);
    }

    @Test
    @DisplayName("文本超限返回 false，且不再增加计数")
    void textOverLimitReservesNothing() {
        AuditQuota quota = new AuditQuota(1, 10, Clock.systemUTC());
        assertThat(quota.tryReserve(1, 0)).isTrue();

        assertThat(quota.tryReserve(1, 0)).isFalse();
        // 被拒的这次不能算进用量：否则日志里的"今日 501 条"会变成一个跟实际调用量无关的数字
        assertThat(quota.usage()).containsExactly(1, 0);
    }

    @Test
    @DisplayName("一条日记要 2 段文本 + N 张图，整批不够就一次都不扣")
    void batchReserveIsAllOrNothing() {
        AuditQuota quota = new AuditQuota(10, 2, Clock.systemUTC());

        // 图不够：整批失败，文本额度也不能被吃掉——否则用户重试时"文字还有额度、图永远没有"
        assertThat(quota.tryReserve(2, 3)).isFalse();
        assertThat(quota.usage()).containsExactly(0, 0);

        assertThat(quota.tryReserve(2, 2)).isTrue();
        assertThat(quota.usage()).containsExactly(2, 2);
    }

    @Test
    @DisplayName("图片与文本额度互不影响")
    void imageQuotaIsIndependent() {
        AuditQuota quota = new AuditQuota(10, 1, Clock.systemUTC());
        assertThat(quota.tryReserve(0, 1)).isTrue();

        assertThat(quota.tryReserve(0, 1)).isFalse();
        // 图片被限住时文本还能用：两者单价相同但用途不同，
        // 合成一个池子会让"图片被刷"连累正常发文字
        assertThat(quota.tryReserve(1, 0)).isTrue();
        assertThat(quota.usage()).containsExactly(1, 1);
    }

    @Test
    @DisplayName("跨过东八区的零点就清零")
    void resetsOnNewDay() {
        SteppingClock clock = new SteppingClock(Instant.parse("2026-12-04T10:00:00Z"), ZONE);
        AuditQuota quota = new AuditQuota(1, 1, clock);
        assertThat(quota.tryReserve(1, 1)).isTrue();

        // 北京时间 2026-12-04 18:00 → 仍限着
        assertThat(quota.tryReserve(1, 1)).isFalse();

        // 北京时间 2026-12-05 00:30（UTC 是 12-04 16:30）→ 已经换天
        clock.set(Instant.parse("2026-12-04T16:30:00Z"));
        assertThat(quota.tryReserve(1, 1)).isTrue();
        assertThat(quota.usage()).containsExactly(1, 1);
    }

    @Test
    @DisplayName("日界线按东八区算，不跟着 UTC 走")
    void dayBoundaryUsesShanghai() {
        // UTC 12-04 15:00 是北京 12-04 23:00，还属于 4 号
        SteppingClock clock = new SteppingClock(Instant.parse("2026-12-04T15:00:00Z"), ZONE);
        AuditQuota quota = new AuditQuota(1, 1, clock);
        assertThat(quota.tryReserve(1, 0)).isTrue();

        // 若按 UTC 算日，这里仍是同一天，会继续被拒；按东八区算已跨到 5 号，应放行
        clock.set(Instant.parse("2026-12-04T16:30:00Z"));
        assertThat(quota.tryReserve(1, 0)).isTrue();
    }

    @Test
    @DisplayName("上限设成 0 或负数表示不限制")
    void nonPositiveLimitDisablesQuota() {
        AuditQuota quota = new AuditQuota(0, -1, Clock.systemUTC());

        for (int i = 0; i < 100; i++) {
            assertThat(quota.tryReserve(1, 1)).isTrue();
        }
    }

    /**
     * 可拨动的时钟。
     *
     * <p>{@link AuditQuota} 会在构造器里调 {@code withZone}，所以这里必须让新实例共享
     * 同一个时间引用——否则 {@code set} 改的是外面那个，配额内部那个纹丝不动，
     * 跨天用例会永远测不出效果。
     */
    private static final class SteppingClock extends Clock {

        private final AtomicReference<Instant> now;
        private final ZoneId zone;

        SteppingClock(Instant start, ZoneId zone) {
            this(new AtomicReference<>(start), zone);
        }

        private SteppingClock(AtomicReference<Instant> now, ZoneId zone) {
            this.now = now;
            this.zone = zone;
        }

        void set(Instant instant) {
            now.set(instant);
        }

        @Override
        public ZoneId getZone() {
            return zone;
        }

        @Override
        public Clock withZone(ZoneId newZone) {
            return new SteppingClock(now, newZone);
        }

        @Override
        public Instant instant() {
            return now.get();
        }
    }
}
