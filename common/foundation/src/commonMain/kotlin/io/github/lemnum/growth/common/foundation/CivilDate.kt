package io.github.lemnum.growth.common.foundation

/**
 * 纯 Kotlin 的公历日期换算（proleptic Gregorian，与 java.time 的公历口径一致）。
 *
 * <p>放在 `common:foundation` 是为了让客户端与服务端共用同一份"本地日期 ↔ UTC 毫秒"算法：
 * 服务端不能依赖平台时间库（common 需要编译到 iOS / JS / 鸿蒙），而"某个月/某一天"的边界
 * 一旦两端各算一份，东八区月初/月末的几个小时里就会落进相邻的月或日。
 *
 * <p>只做基础换算与校验，不承载具体业务口径（业务规则放 `common:business`）。
 */
object CivilDate {

    /** 一天的毫秒数。 */
    const val MILLIS_PER_DAY: Long = 86_400_000L

    /** 时区偏移的合法范围（±18 小时）：配置写坏就应尽早失败，不在运行期默默算错。 */
    const val MAX_TZ_OFFSET_MINUTES: Int = 18 * 60

    private val MONTH_PATTERN = Regex("^\\d{4}-(0[1-9]|1[0-2])$")
    private val DAY_PATTERN = Regex("^\\d{4}-(0[1-9]|1[0-2])-(0[1-9]|[12]\\d|3[01])$")

    /** 公历闰年：能被 4 整除，但世纪年需能被 400 整除。 */
    fun isLeapYear(year: Int): Boolean =
        (year % 4 == 0 && year % 100 != 0) || year % 400 == 0

    /** 某年某月的天数；非法月份返回 0。 */
    fun daysInMonth(year: Int, month: Int): Int = when (month) {
        1, 3, 5, 7, 8, 10, 12 -> 31
        4, 6, 9, 11 -> 30
        2 -> if (isLeapYear(year)) 29 else 28
        else -> 0
    }

    /**
     * 公历日期 → epoch day（1970-01-01 为 0）。
     *
     * <p>天数计算用 Howard Hinnant 的 `days_from_civil` 算法：把 400 年当一个纪元，
     * 用整数运算一次算完，不依赖平台时间库、不受夏令时影响。
     * 调用方负责保证 month ∈ 1..12、day ∈ 1..daysInMonth。
     */
    fun epochDay(year: Int, month: Int, day: Int): Long {
        val y = if (month <= 2) year - 1 else year
        val era = (if (y >= 0) y else y - 399) / 400
        val yoe = y - era * 400
        val doy = (153 * (month + if (month > 2) -3 else 9) + 2) / 5 + day - 1
        val doe = yoe * 365 + yoe / 4 - yoe / 100 + doy
        return era * 146097L + doe - 719468L
    }

    /** epoch day → 年。 */
    fun yearOf(epochDay: Long): Int {
        val z = epochDay + 719468L
        val era = (if (z >= 0) z else z - 146096L) / 146097L
        val doe = z - era * 146097L
        val yoe = (doe - doe / 1460 + doe / 36524 - doe / 146096) / 365
        val y = yoe + era * 400
        val doy = doe - (365 * yoe + yoe / 4 - yoe / 100)
        val mp = (5 * doy + 2) / 153
        val m = mp + if (mp < 10) 3 else -9
        return (y + if (m <= 2) 1 else 0).toInt()
    }

    /** epoch day → 月（1..12）。 */
    fun monthOf(epochDay: Long): Int {
        val z = epochDay + 719468L
        val era = (if (z >= 0) z else z - 146096L) / 146097L
        val doe = z - era * 146097L
        val yoe = (doe - doe / 1460 + doe / 36524 - doe / 146096) / 365
        val doy = doe - (365 * yoe + yoe / 4 - yoe / 100)
        val mp = (5 * doy + 2) / 153
        return (mp + if (mp < 10) 3 else -9).toInt()
    }

    /** epoch day → 日（1..31）。 */
    fun dayOf(epochDay: Long): Int {
        val z = epochDay + 719468L
        val era = (if (z >= 0) z else z - 146096L) / 146097L
        val doe = z - era * 146097L
        val yoe = (doe - doe / 1460 + doe / 36524 - doe / 146096) / 365
        val doy = doe - (365 * yoe + yoe / 4 - yoe / 100)
        val mp = (5 * doy + 2) / 153
        return (doy - (153 * mp + 2) / 5 + 1).toInt()
    }

    /**
     * 解析 `yyyy-MM-dd`，返回 epoch day；格式不对或日子不存在（如 2026-02-31）返回 null。
     *
     * <p>不做"顺延到 3 月"之类的兜底：静默改日期比直接拒绝更难排查。
     */
    fun parseDay(text: String?): Long? {
        if (text == null || !DAY_PATTERN.matches(text)) {
            return null
        }
        val year = text.substring(0, 4).toInt()
        val month = text.substring(5, 7).toInt()
        val day = text.substring(8, 10).toInt()
        if (day > daysInMonth(year, month)) {
            return null
        }
        return epochDay(year, month, day)
    }

    /**
     * 解析 `yyyy-MM`，返回 `[year, month]`；格式不对返回 null。
     */
    fun parseMonth(text: String?): IntArray? {
        if (text == null || !MONTH_PATTERN.matches(text)) {
            return null
        }
        return intArrayOf(text.substring(0, 4).toInt(), text.substring(5, 7).toInt())
    }

    /** 本地某天 00:00 对应的 UTC 毫秒：`epochDay * 一天 - 偏移`。 */
    fun startOfDayMillis(epochDay: Long, tzOffsetMinutes: Int): Long =
        epochDay * MILLIS_PER_DAY - tzOffsetMinutes * 60_000L

    /**
     * UTC 毫秒 → 本地日期的 epoch day。
     *
     * <p>用 `floorDiv` 而不是截断除法：1970 年以前的时间戳会产生负余数，
     * 截断除法会把它们算到后一天。
     */
    fun localEpochDay(epochMillis: Long, tzOffsetMinutes: Int): Long {
        val shifted = epochMillis + tzOffsetMinutes * 60_000L
        val days = shifted / MILLIS_PER_DAY
        return if (shifted < 0 && shifted % MILLIS_PER_DAY != 0L) days - 1 else days
    }

    /** 某个 epoch day 的本地 `MM-dd`。 */
    fun monthDayOf(epochDay: Long): String {
        val month = monthOf(epochDay)
        val day = dayOf(epochDay)
        return month.toString().padStart(2, '0') + "-" + day.toString().padStart(2, '0')
    }

    /** 某个 epoch day 的本地 `yyyy-MM-dd`。 */
    fun isoDayOf(epochDay: Long): String =
        yearOf(epochDay).toString().padStart(4, '0') + "-" + monthDayOf(epochDay)

    /** 日期加减天数：纯 epoch day 整数运算。 */
    fun plusDays(epochDay: Long, days: Long): Long = epochDay + days

    /**
     * 日期加减月数，与 `java.time.LocalDate.plusMonths` 同口径：月末溢出时夹到当月最后一天
     * （2024-01-31 + 1 月 = 2024-02-29）。
     *
     * <p>不引平台时间库是 common 的硬约束，所以这里手算并保持与 JDK 语义逐例一致
     * （生长月龄、接种计划的"生日 + 月龄"都依赖它）。
     */
    fun plusMonths(epochDay: Long, months: Int): Long {
        val total = yearOf(epochDay) * 12 + (monthOf(epochDay) - 1) + months
        val year = floorDiv(total, 12)
        val month = total - year * 12 + 1
        val day = minOf(dayOf(epochDay), daysInMonth(year, month))
        return epochDay(year, month, day)
    }

    /** 日期加减年数（按 12 个月走，闰日 02-29 + 1 年 = 次年 02-28）。 */
    fun plusYears(epochDay: Long, years: Int): Long = plusMonths(epochDay, years * 12)

    /**
     * 两个日期之间相差的完整月数，与 `ChronoUnit.MONTHS.between(from, to)` 同口径：
     * 先算月差，再按"日不足退回一个月"修正（2024-01-31 → 2024-02-29 = 0）。
     */
    fun monthsBetween(from: Long, to: Long): Int {
        var months = (yearOf(to) * 12 + monthOf(to)) - (yearOf(from) * 12 + monthOf(from))
        if (dayOf(to) < dayOf(from)) {
            months -= 1
        }
        return months
    }

    /** 两个日期之间相差的天数（`to - from`）。 */
    fun daysBetween(from: Long, to: Long): Int = (to - from).toInt()

    /** 向下取整除法：不依赖平台 Math.floorDiv（common 只允许 Kotlin 标准库）。 */
    private fun floorDiv(a: Int, b: Int): Int {
        var q = a / b
        if (a % b != 0 && (a < 0) != (b < 0)) {
            q -= 1
        }
        return q
    }
}
