package io.github.lemnum.growth.common.domain.growth

import io.github.lemnum.growth.common.domain.shared.DomainException

/**
 * 生长记录的领域规则：指标白名单、三项范围校验、单位换算与展示值。
 *
 * <p><b>三项范围校验只在这里做一遍</b>（400/1046）：前端再抄一份就是养两套会漂移的判断，
 * 而漂移之后"填了 300 cm 没报错"会被当成服务端放行。
 *
 * <p><b>范围只看输入值，不看放大后的整数</b>：`249.99` 该放过，放大成 2500 也仍然是
 * 249.99 cm；反过来拿整数去比，边界会跟着单位一起漂。
 *
 * <p>没量的一项写 `null` 而不是 0：0 厘米会在曲线上画出一个贴地点，看起来像
 * "这个月一点没长"——那是完全不同的结论。
 */
object GrowthRules {

    const val HEIGHT_MIN_CM: Double = 30.0
    const val HEIGHT_MAX_CM: Double = 250.0
    const val WEIGHT_MIN_KG: Double = 0.5
    const val WEIGHT_MAX_KG: Double = 150.0
    const val HEAD_MIN_CM: Double = 20.0
    const val HEAD_MAX_CM: Double = 70.0

    /** 允许的指标（头围只做记录，不参与百分位参考，见 [GrowthReference.of]）。 */
    val METRICS: Set<String> = setOf("height", "weight", "head")

    /**
     * 校验指标并原样返回；非法值抛 400/1045。
     *
     * <p>返回归一后的值而不是布尔，调用方可以直接把入参替换成结果，避免"校验用了 A、
     * 后面分支用了 B"。
     */
    @JvmStatic
    fun requireMetric(metric: String?): String {
        if (metric == null || metric !in METRICS) {
            throw DomainException(1045, "metric 只能是 height、weight 或 head")
        }
        return metric
    }

    /** 三项全空直接拒（400/1045）：一条什么都没量的记录只是一行占位，还会占掉当天唯一位置。 */
    @JvmStatic
    fun requireAnyInput(heightCm: Double?, weightKg: Double?, headCm: Double?) {
        if (heightCm == null && weightKg == null && headCm == null) {
            throw DomainException(1045, "身高、体重、头围至少填一项")
        }
    }

    /** 身高（cm）→ 存储整数（mm）；null 原样返回。 */
    @JvmStatic
    fun heightMm(cm: Double?): Int? = toScaled("身高", cm, HEIGHT_MIN_CM, HEIGHT_MAX_CM, "cm", 10)

    /** 体重（kg）→ 存储整数（g）；null 原样返回。 */
    @JvmStatic
    fun weightG(kg: Double?): Int? = toScaled("体重", kg, WEIGHT_MIN_KG, WEIGHT_MAX_KG, "kg", 1000)

    /** 头围（cm）→ 存储整数（mm）；null 原样返回。 */
    @JvmStatic
    fun headMm(cm: Double?): Int? = toScaled("头围", cm, HEAD_MIN_CM, HEAD_MAX_CM, "cm", 10)

    /** 指标对应的展示单位：体重 kg，其余 cm。 */
    @JvmStatic
    fun unitOf(metric: String): String = if ("weight" == metric) "kg" else "cm"

    /** 存储整数 → 指标展示值；该指标没有记录时返回 null。 */
    @JvmStatic
    fun valueOf(metric: String, heightMm: Int?, weightG: Int?, headMm: Int?): Double? = when (metric) {
        "height" -> cmFromMm(heightMm)
        "weight" -> kgFromG(weightG)
        "head" -> cmFromMm(headMm)
        else -> null
    }

    @JvmStatic
    fun cmFromMm(mm: Int?): Double? = mm?.let { it / 10.0 }

    @JvmStatic
    fun kgFromG(g: Int?): Double? = g?.let { it / 1000.0 }

    private fun toScaled(label: String, value: Double?, min: Double, max: Double, unit: String, scale: Int): Int? {
        if (value == null) {
            return null
        }
        if (!value.isFinite() || value < min || value > max) {
            throw DomainException(
                1046,
                label + "应在 " + trimNumber(min) + "–" + trimNumber(max) + " " + unit + " 之间",
            )
        }
        // 与原 Java Math.round 语义一致：正数四舍五入用 floor(x + 0.5)，不用 ties-to-even 的 round()
        return kotlin.math.floor(value * scale + 0.5).toInt()
    }

    /** 30.0 打印成 "30"，0.5 打印成 "0.5"：错误文案里出现 "30.0–250.0" 很像程序在说话。 */
    private fun trimNumber(value: Double): String =
        if (value == kotlin.math.floor(value)) value.toLong().toString() else value.toString()
}
