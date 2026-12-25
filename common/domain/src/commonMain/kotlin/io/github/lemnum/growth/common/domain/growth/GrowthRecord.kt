package io.github.lemnum.growth.common.domain.growth

import io.github.lemnum.growth.common.domain.shared.CivilDay
import io.github.lemnum.growth.common.domain.shared.DomainException

/**
 * 生长记录（身高 / 体重 / 头围，一个宝宝一天一条）。
 *
 * <p>指标单位换算与范围校验复用 [GrowthRules]（1045/1046），测量日规则在本类：
 * 格式不对、晚于今天、早于宝宝生日共用一个错误码 1047，文案分开说清具体哪里不对。
 * 生日格式异常（历史数据）时由调用方传 null 跳过下限校验——历史数据的问题不该由家长承担。
 */
data class GrowthRecord(
    val measuredOn: CivilDay,
    val heightMm: Int?,
    val weightG: Int?,
    val headMm: Int?,
) {

    companion object {
        /**
         * 从用户输入构造一条已校验的记录。
         *
         * @param birthday 宝宝生日；null 表示生日缺失或格式异常，跳过"不早于生日"这一条
         * @param today    今天（由调用方从注入时钟换算）
         */
        @JvmStatic
        fun measure(rawMeasuredOn: String?, birthday: CivilDay?, today: CivilDay,
                    heightCm: Double?, weightKg: Double?, headCm: Double?): GrowthRecord {
            GrowthRules.requireAnyInput(heightCm, weightKg, headCm)

            val text = rawMeasuredOn?.trim() ?: ""
            val day = CivilDay.parse(text)
                ?: throw DomainException.validation(1047, "日期格式不对，应写成 2026-11-20 这样")
            if (day.isAfter(today)) {
                throw DomainException.validation(1047, "测量日期不能晚于今天")
            }
            if (birthday != null && day.isBefore(birthday)) {
                throw DomainException.validation(1047, "测量日期不能早于宝宝的生日")
            }

            return GrowthRecord(
                measuredOn = day,
                heightMm = GrowthRules.heightMm(heightCm),
                weightG = GrowthRules.weightG(weightKg),
                headMm = GrowthRules.headMm(headCm),
            )
        }
    }
}
