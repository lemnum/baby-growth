package io.github.lemnum.growth.common.business.notification

import io.github.lemnum.growth.common.domain.shared.CivilDay

/**
 * 互动摘要（每晚聚合）的时间窗口口径。
 *
 * <p>窗口以"本地当天零点"为下界：只统计今天新增的赞和评论，昨天 20:00 之后的互动不会混进
 * 今天的汇总；幂等键也按当天零点切（每人每天最多一条）。时区偏移必须与日记 / 相册同源
 * （`app.album.tz-offset-minutes`）。
 */
object DigestWindow {

    /** 某时刻所在本地日的零点（UTC 毫秒）。 */
    @JvmStatic
    fun dayStartMillis(now: Long, tzOffsetMinutes: Int): Long {
        val today = CivilDay.ofLocalMillis(now, tzOffsetMinutes)
        return CivilDay.startOfDayMillis(today, tzOffsetMinutes)
    }

    /**
     * 有效水位：水位只在"同一天内已经跑过"时才有意义；跨天一律回到当天零点，
     * 避免把昨天的互动带进来。
     */
    @JvmStatic
    fun effectiveSince(watermark: Long?, dayStartMillis: Long): Long =
        if (watermark == null) dayStartMillis else maxOf(watermark, dayStartMillis)

    /** 每人每天的幂等键（按当天零点切）。 */
    @JvmStatic
    fun dedupeKey(userId: Long, dayStartMillis: Long): String =
        "interaction_digest:$userId:$dayStartMillis"
}
