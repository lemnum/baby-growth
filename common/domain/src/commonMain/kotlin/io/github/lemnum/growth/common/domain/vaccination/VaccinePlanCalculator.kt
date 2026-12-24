package io.github.lemnum.growth.common.domain.vaccination

import io.github.lemnum.growth.common.domain.shared.CivilDay
import io.github.lemnum.growth.common.domain.shared.DomainException

/** 目录剂次对排期的最小约束：剂次月龄与最短间隔天数。 */
data class PlanDose(val ageMonth: Int, val minIntervalDays: Int?)

/**
 * 疫苗计划日与接种入参的纯计算/校验（领域服务）。
 *
 * <p>这些计算**不落库**：计划日随时由生日/月龄/偏移量派生，改生日或改计划日都会让它变；
 * 入参校验（日期格式、范围、自由文本长度）在新增、改期、记录接种三条写路径上共用同一份口径。
 */
object VaccinePlanCalculator {

    private const val DATE_HINT = "格式不对，应写成 2026-11-20 这样"

    /**
     * 逐剂算计划日。
     *
     * <p>第 1 剂 = max(生日+月龄, 今天)：按程序算出的推荐日已经过去时取今天，
     * 否则补一个过去的日期会让它一进表就是逾期红字。
     * 第 k 剂 = max(本剂月龄对应日, 前一剂 + min_interval_days)：两个约束都要满足，
     * 且不让它们全挤在今天。间隔为空按 0 算——那是"没有建议间隔"，不是"同一天打两针"的许可，
     * 因为前一个约束仍然把月龄差算进去了。
     */
    @JvmStatic
    fun planDates(
        doses: List<PlanDose>,
        start: Int,
        count: Int,
        birthday: CivilDay?,
        today: CivilDay,
        explicitFirst: CivilDay?,
    ): List<CivilDay> {
        val dates = ArrayList<CivilDay>(count)
        var previous: CivilDay? = null
        for (i in 0 until count) {
            val dose = doses[start - 1 + i]
            val base = birthday?.plusMonths(dose.ageMonth) ?: today
            val planned: CivilDay
            if (previous == null) {
                planned = explicitFirst ?: laterOf(base, today)
            } else {
                val gap = dose.minIntervalDays ?: 0
                planned = laterOf(base, previous.plusDays(gap))
            }
            dates.add(planned)
            previous = planned
        }
        return dates
    }

    /**
     * 组标题里的剂次区间：单剂写 `第k/总剂`，多剂写 `第起–止剂`（不重复分母——
     * 分母已经在每行的 doseLabel 上）。
     */
    @JvmStatic
    fun doseRangeLabel(start: Int, count: Int, total: Int): String {
        val end = start + count - 1
        return if (count == 1) "第${start}/${total}剂" else "第${start}–${end}剂"
    }

    /** 阶段文案：0 → 出生，<24 → n月龄，整年 → n周岁，其余 → n岁m月，null → 其他。 */
    @JvmStatic
    fun stageLabel(ageMonth: Int?): String {
        if (ageMonth == null) {
            return "其他"
        }
        if (ageMonth == 0) {
            return "出生"
        }
        if (ageMonth < 24) {
            return "${ageMonth}月龄"
        }
        if (ageMonth % 12 == 0) {
            return "${ageMonth / 12}周岁"
        }
        return "${ageMonth / 12}岁${ageMonth % 12}月"
    }

    /**
     * 计划日：不早于生日、不晚于一年以后（范围两端都要管，否则能排出"5 年后打"的计划）。
     */
    @JvmStatic
    fun requirePlanDay(text: String?, birthday: CivilDay?, today: CivilDay): CivilDay {
        val day = requireDay(text, "计划日期")
        if (day.isAfter(today.plusYears(1))) {
            throw DomainException.validation(1047, "计划日期不能晚于一年以后")
        }
        if (birthday != null && day.isBefore(birthday)) {
            throw DomainException.validation(1047, "计划日期不能早于宝宝的生日")
        }
        return day
    }

    /** 接种日：不早于生日、不晚于今天（晚于今天等于记了一次还没发生的事）。 */
    @JvmStatic
    fun requireVaccinatedDay(text: String?, birthday: CivilDay?, today: CivilDay): CivilDay {
        val day = requireDay(text, "接种日期")
        if (day.isAfter(today)) {
            throw DomainException.validation(1047, "接种日期不能晚于今天")
        }
        if (birthday != null && day.isBefore(birthday)) {
            throw DomainException.validation(1047, "接种日期不能早于宝宝的生日")
        }
        return day
    }

    private fun requireDay(text: String?, label: String): CivilDay {
        val trimmed = text?.trim().orEmpty()
        return CivilDay.parse(trimmed)
            ?: throw DomainException.validation(1047, "$label$DATE_HINT")
    }

    /**
     * 自由文本（地点 / 备注 / 不接种原因）：trim 后为空视为"清空"给 null，
     * 超长抛 1053（文案 `{label}最多 N 个字`）。
     */
    @JvmStatic
    fun requireText(value: String?, max: Int, label: String): String? {
        if (value == null) {
            return null
        }
        val trimmed = value.trim()
        if (trimmed.isEmpty()) {
            return null
        }
        if (trimmed.length > max) {
            throw DomainException.validation(1053, "${label}最多 $max 个字")
        }
        return trimmed
    }

    private fun laterOf(a: CivilDay, b: CivilDay): CivilDay = if (a.isAfter(b)) a else b
}
