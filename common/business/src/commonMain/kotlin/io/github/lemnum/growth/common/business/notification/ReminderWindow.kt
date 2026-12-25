package io.github.lemnum.growth.common.business.notification

import io.github.lemnum.growth.common.domain.shared.CivilDay

/**
 * 疫苗接种提醒的时间窗口口径：提前一天，按「计划日 == 明天」筛出待提醒剂次。
 *
 * <p>计划日与接种表完全同源：`planned_on` 非空用它，否则 `birthday + 月龄 + offset_days`。
 * 已接种 / 标记不接种 / 未定日子的行不参与提醒（由调用方按 `status=pending` 过滤）。
 */
object ReminderWindow {

    /** 提前提醒的天数（宝宝明天要接种的，今天推）。 */
    const val DAYS_AHEAD: Int = 1

    /**
     * 一剂疫苗的计划日；算不出（未定日子且缺生日/月龄，或日期格式非法）返回 null。
     */
    @JvmStatic
    fun plannedDay(plannedOn: String?, birthday: String?, doseAgeMonth: Int?, offsetDays: Int): CivilDay? {
        if (!plannedOn.isNullOrBlank()) {
            return CivilDay.parse(plannedOn)
        }
        if (birthday.isNullOrBlank() || doseAgeMonth == null) {
            return null
        }
        val born = CivilDay.parse(birthday) ?: return null
        return born.plusMonths(doseAgeMonth).plusDays(offsetDays)
    }

    /** 计划日是否正好落在目标日（明天）。 */
    @JvmStatic
    fun isDueOn(plannedDay: CivilDay?, targetDay: CivilDay): Boolean =
        plannedDay != null && plannedDay.epochDay == targetDay.epochDay

    /** 今天对应的提醒目标日（明天）。 */
    @JvmStatic
    fun targetDay(today: CivilDay): CivilDay = today.plusDays(DAYS_AHEAD)
}
