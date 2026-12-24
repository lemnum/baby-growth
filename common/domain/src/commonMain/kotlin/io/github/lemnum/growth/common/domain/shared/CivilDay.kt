package io.github.lemnum.growth.common.domain.shared

import io.github.lemnum.growth.common.foundation.CivilDate

/**
 * 公历日值对象（epoch day，本地日历日）。
 *
 * <p>领域层不依赖 `java.time`（common 要编译到 iOS / JS / 鸿蒙），日期统一用
 * [epochDay]（1970-01-01 为 0）；[CivilDate] 负责与年月日互转。
 * 不做"带时区的瞬间"：瞬间用 epoch 毫秒（`Long`）或 `CivilDay + 偏移分钟` 表达。
 */
data class CivilDay(val epochDay: Long) : Comparable<CivilDay> {

    fun iso(): String = CivilDate.isoDayOf(epochDay)

    fun monthDay(): String = CivilDate.monthDayOf(epochDay)

    fun plusDays(days: Int): CivilDay = CivilDay(epochDay + days)

    fun plusMonths(months: Int): CivilDay = CivilDay(CivilDate.plusMonths(epochDay, months))

    fun plusYears(years: Int): CivilDay = CivilDay(CivilDate.plusYears(epochDay, years))

    fun isBefore(other: CivilDay): Boolean = epochDay < other.epochDay

    fun isAfter(other: CivilDay): Boolean = epochDay > other.epochDay

    /** 到 [other] 相差的天数（`other - this`，可为负）。 */
    fun daysUntil(other: CivilDay): Int = (other.epochDay - epochDay).toInt()

    /** 到 [other] 相差的完整月数（与 `ChronoUnit.MONTHS.between` 同口径）。 */
    fun monthsUntil(other: CivilDay): Int = CivilDate.monthsBetween(epochDay, other.epochDay)

    override fun compareTo(other: CivilDay): Int = epochDay.compareTo(other.epochDay)

    override fun toString(): String = iso()

    companion object {
        @JvmStatic
        fun of(epochDay: Long): CivilDay = CivilDay(epochDay)

        /** 解析 `yyyy-MM-dd`；格式不对或日子不存在（2026-02-31）返回 null。 */
        @JvmStatic
        fun parse(text: String?): CivilDay? = CivilDate.parseDay(text)?.let { CivilDay(it) }

        /** 某个时刻在给定本地时区偏移下对应的那一天。 */
        @JvmStatic
        fun ofLocalMillis(epochMillis: Long, tzOffsetMinutes: Int): CivilDay =
            CivilDay(CivilDate.localEpochDay(epochMillis, tzOffsetMinutes))

        /** 这一天的本地 00:00 对应的 UTC 毫秒。 */
        @JvmStatic
        fun startOfDayMillis(day: CivilDay, tzOffsetMinutes: Int): Long =
            CivilDate.startOfDayMillis(day.epochDay, tzOffsetMinutes)
    }
}
