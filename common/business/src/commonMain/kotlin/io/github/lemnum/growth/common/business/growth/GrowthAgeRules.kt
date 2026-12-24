package io.github.lemnum.growth.common.business.growth

import io.github.lemnum.growth.common.foundation.CivilDate

/**
 * 月龄换算：`(测量日 − 生日) / 30.4375`，保留一位小数。
 *
 * <p>用 365.25 / 12 而不是整月 30 天：30 天会让 12 个月的孩子算成 12.2 个月。
 * 保留一位是给"列表写 6 个月、图上落在 5.6 个月"这种差别一个共同来源：
 * 两处都用这个数，前端只负责四舍五入显示。
 *
 * <p>月龄由服务端按日期实时算、不落库：档案支持改生日，一旦落库就会在改生日后集体错位。
 */
object GrowthAgeRules {

    /** 月龄换算分母：365.25 / 12。 */
    const val DAYS_PER_MONTH: Double = 30.4375

    /**
     * @return 月龄（一位小数）；生日或测量日任一无法解析时返回 `null`。
     *
     * <p>返回 null 而不是抛异常：一条历史数据格式异常只该让这条的月龄按 0 处理，
     * 不该让整个列表 500。由用例层决定如何记录告警。
     */
    @JvmStatic
    fun ageMonths(birthday: String?, measuredOn: String?): Double? {
        val born = CivilDate.parseDay(birthday) ?: return null
        val measured = CivilDate.parseDay(measuredOn) ?: return null
        val days = measured - born
        return kotlin.math.floor(days / DAYS_PER_MONTH * 10 + 0.5) / 10.0
    }
}
