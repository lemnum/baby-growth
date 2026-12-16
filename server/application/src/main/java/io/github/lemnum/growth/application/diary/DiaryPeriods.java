package io.github.lemnum.growth.application.diary;

import io.github.lemnum.growth.application.error.BizException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.regex.Pattern;

/**
 * "本地的某个月 / 某一天" → UTC 毫秒区间。日记时间轴与相册共用同一份换算。
 *
 * <p>{@code post_time} 存 UTC 毫秒，而"11 月"、"12 月 14 日"是用户眼里的本地时间。
 * 按 UTC 切区间会让东八区用户在月初/月末的几小时里落进相邻的月或日——只在贴边时错，
 * 肉眼测不出来。偏移由 {@code app.album.tz-offset-minutes} 决定，**索引聚合与分页边界必须同源**。
 *
 * <p>日期串不做"猜一个整月/整天"的兜底：静默忽略非法值等于把筛选条件整个丢掉，
 * 用户会以为"这个月就这么多条"。
 */
final class DiaryPeriods {

    /** 时区偏移的合法范围（±18 小时）。配置写坏就启动失败，不要在运行期默默算错日期。 */
    static final int MAX_TZ_OFFSET_MINUTES = 18 * 60;

    /** {@code yyyy-MM}。用正则先挡一道，错误文案要稳定（前端按 400 弹 toast）。 */
    private static final Pattern MONTH = Pattern.compile("^\\d{4}-(0[1-9]|1[0-2])$");

    /** {@code yyyy-MM-dd}。2 月 31 日这类"格式对但日子不存在"由 {@link LocalDate#parse} 挡住。 */
    private static final Pattern DAY = Pattern.compile("^\\d{4}-(0[1-9]|1[0-2])-(0[1-9]|[12]\\d|3[01])$");

    private static final String MONTH_MESSAGE = "月份格式不正确，应为 yyyy-MM";
    private static final String DAY_MESSAGE = "日期格式不正确，应为 yyyy-MM-dd";

    private DiaryPeriods() {
    }

    static void validateTzOffset(int tzOffsetMinutes) {
        if (tzOffsetMinutes < -MAX_TZ_OFFSET_MINUTES || tzOffsetMinutes > MAX_TZ_OFFSET_MINUTES) {
            throw new IllegalArgumentException(
                    "app.album.tz-offset-minutes 超出 ±18 小时：" + tzOffsetMinutes);
        }
    }

    static ZoneOffset offset(int tzOffsetMinutes) {
        return ZoneOffset.ofTotalSeconds(tzOffsetMinutes * 60);
    }

    /** 本地月的 {@code [start, end)} 毫秒区间。 */
    static long[] monthBounds(String month, int tzOffsetMinutes) {
        if (month == null || !MONTH.matcher(month).matches()) {
            throw BizException.badRequest(1026, MONTH_MESSAGE);
        }
        YearMonth ym;
        try {
            ym = YearMonth.parse(month);
        } catch (RuntimeException ex) {
            // 正则已挡住格式问题，走到这里是年份越界之类；给同一句文案，不泄漏解析细节
            throw BizException.badRequest(1026, MONTH_MESSAGE);
        }
        ZoneOffset offset = offset(tzOffsetMinutes);
        long start = ym.atDay(1).atStartOfDay().toInstant(offset).toEpochMilli();
        long end = ym.plusMonths(1).atDay(1).atStartOfDay().toInstant(offset).toEpochMilli();
        return new long[]{start, end};
    }

    /**
     * 本地「今天」：{@code monthDay} 为 {@code MM-dd}，{@code todayStart} 为今天本地 00:00 的 UTC 毫秒。
     *
     * <p>「历史上的今天」的日记列表与相册图片流共用这一份算法：两处各算一次的话，
     * 跨零点或改了时区配置后一个含今天、一个不含今天，用户会看到"首页说有 9 条、相册说 8 张"。
     * {@code todayStart} 用于排除今天（{@code post_time < todayStart}），不做"非闰年回退到 2 月 28 日"的猜测。
     */
    static Today today(int tzOffsetMinutes, Clock clock) {
        ZoneOffset offset = offset(tzOffsetMinutes);
        LocalDate today = LocalDate.now(clock.withZone(offset));
        long todayStart = today.atStartOfDay().toInstant(offset).toEpochMilli();
        String monthDay = String.format("%02d-%02d", today.getMonthValue(), today.getDayOfMonth());
        return new Today(monthDay, todayStart);
    }

    /**
     * 任意时刻在本地时区下的月日（{@code MM-dd}）。
     *
     * <p>给"以某条日记的日期为锚点"的查询用（日记详情的「历史上的这一天」）：
     * 与 {@link #today} 同一份偏移算法，锚点月日与「今天」比较时不会各自换算。
     */
    static String monthDayOf(long epochMillis, int tzOffsetMinutes) {
        LocalDate date = Instant.ofEpochMilli(epochMillis)
                .atOffset(offset(tzOffsetMinutes))
                .toLocalDate();
        return String.format("%02d-%02d", date.getMonthValue(), date.getDayOfMonth());
    }

    /** 本地今天：{@code monthDay} 为 {@code MM-dd}；{@code todayStart} 为本地今天 00:00 的 UTC 毫秒。 */
    record Today(String monthDay, long todayStart) {
    }

    /** 本地日的 {@code [start, end)} 毫秒区间。 */
    static long[] dayBounds(String day, int tzOffsetMinutes) {
        if (day == null || !DAY.matcher(day).matches()) {
            throw BizException.badRequest(1026, DAY_MESSAGE);
        }
        LocalDate date;
        try {
            date = LocalDate.parse(day);
        } catch (RuntimeException ex) {
            // 例如 2026-02-31：格式对但日子不存在，同样按参数错误回，不做"顺延到 3 月"的兜底
            throw BizException.badRequest(1026, DAY_MESSAGE);
        }
        ZoneOffset offset = offset(tzOffsetMinutes);
        long start = date.atStartOfDay().toInstant(offset).toEpochMilli();
        long end = date.plusDays(1).atStartOfDay().toInstant(offset).toEpochMilli();
        return new long[]{start, end};
    }
}
