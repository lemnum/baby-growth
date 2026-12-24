package io.github.lemnum.growth.common.business.diary

import io.github.lemnum.growth.common.domain.shared.DomainException
import io.github.lemnum.growth.common.foundation.CivilDate

/**
 * "本地的某个月 / 某一天" → UTC 毫秒区间。日记时间轴与相册共用同一份换算。
 *
 * <p>`post_time` 存 UTC 毫秒，而"11 月"、"12 月 14 日"是用户眼里的本地时间。
 * 按 UTC 切区间会让东八区用户在月初/月末的几小时里落进相邻的月或日——只在贴边时错，
 * 肉眼测不出来。偏移由 `app.album.tz-offset-minutes` 决定，**索引聚合与分页边界必须同源**。
 *
 * <p>日期串不做"猜一个整月/整天"的兜底：静默忽略非法值等于把筛选条件整个丢掉，
 * 用户会以为"这个月就这么多条"。
 *
 * <p>算法只依赖 `common:foundation` 的纯 Kotlin 日历换算：客户端与 Java 服务端引用的是
 * 同一份实现，不需要平台时间库（common 要编到 iOS / JS / 鸿蒙）。
 */
object DiaryPeriods {

    /** 时区偏移的合法范围（±18 小时）。配置写坏就启动失败，不要在运行期默默算错日期。 */
    const val MAX_TZ_OFFSET_MINUTES: Int = CivilDate.MAX_TZ_OFFSET_MINUTES

    private const val MONTH_MESSAGE = "月份格式不正确，应为 yyyy-MM"
    private const val DAY_MESSAGE = "日期格式不正确，应为 yyyy-MM-dd"

    @JvmStatic
    fun validateTzOffset(tzOffsetMinutes: Int) {
        if (tzOffsetMinutes < -MAX_TZ_OFFSET_MINUTES || tzOffsetMinutes > MAX_TZ_OFFSET_MINUTES) {
            throw IllegalArgumentException(
                "app.album.tz-offset-minutes 超出 ±18 小时：$tzOffsetMinutes",
            )
        }
    }

    /** 本地月的 `[start, end)` 毫秒区间。 */
    @JvmStatic
    fun monthBounds(month: String?, tzOffsetMinutes: Int): LongArray {
        val ym = CivilDate.parseMonth(month)
            ?: throw DomainException(1026, MONTH_MESSAGE)
        val year = ym[0]
        val monthOfYear = ym[1]
        val startDay = CivilDate.epochDay(year, monthOfYear, 1)
        val endDay = if (monthOfYear == 12) {
            CivilDate.epochDay(year + 1, 1, 1)
        } else {
            CivilDate.epochDay(year, monthOfYear + 1, 1)
        }
        return longArrayOf(
            CivilDate.startOfDayMillis(startDay, tzOffsetMinutes),
            CivilDate.startOfDayMillis(endDay, tzOffsetMinutes),
        )
    }

    /** 本地日的 `[start, end)` 毫秒区间。 */
    @JvmStatic
    fun dayBounds(day: String?, tzOffsetMinutes: Int): LongArray {
        val startDay = CivilDate.parseDay(day)
        ?: throw DomainException(1026, DAY_MESSAGE)
        return longArrayOf(
            CivilDate.startOfDayMillis(startDay, tzOffsetMinutes),
            CivilDate.startOfDayMillis(startDay + 1, tzOffsetMinutes),
        )
    }

    /**
     * 本地「今天」：`monthDay` 为 `MM-dd`，`todayStart` 为今天本地 00:00 的 UTC 毫秒。
     *
     * <p>「历史上的今天」的日记列表与相册图片流共用这一份算法：两处各算一次的话，
     * 跨零点或改了时区配置后一个含今天、一个不含今天，用户会看到"首页说有 9 条、相册说 8 张"。
     * `todayStart` 用于排除今天（`post_time < todayStart`），不做"非闰年回退到 2 月 28 日"的猜测。
     *
     * @param nowMillis 当前时刻的 UTC 毫秒（由用例层注入的 `Clock` 取得）
     */
    @JvmStatic
    fun today(tzOffsetMinutes: Int, nowMillis: Long): Today {
        val todayDay = CivilDate.localEpochDay(nowMillis, tzOffsetMinutes)
        return Today(
            CivilDate.monthDayOf(todayDay),
            CivilDate.startOfDayMillis(todayDay, tzOffsetMinutes),
        )
    }

    /**
     * 任意时刻在本地时区下的月日（`MM-dd`）。
     *
     * <p>给"以某条日记的日期为锚点"的查询用（日记详情的「历史上的这一天」）：
     * 与 [today] 同一份偏移算法，锚点月日与「今天」比较时不会各自换算。
     */
    @JvmStatic
    fun monthDayOf(epochMillis: Long, tzOffsetMinutes: Int): String =
        CivilDate.monthDayOf(CivilDate.localEpochDay(epochMillis, tzOffsetMinutes))

    /** 本地今天：`monthDay` 为 `MM-dd`；`todayStart` 为本地今天 00:00 的 UTC 毫秒。 */
    data class Today(val monthDay: String, val todayStart: Long)
}
