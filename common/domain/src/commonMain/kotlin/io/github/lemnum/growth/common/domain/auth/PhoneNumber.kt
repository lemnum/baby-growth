package io.github.lemnum.growth.common.domain.auth

import io.github.lemnum.growth.common.domain.shared.DomainException

/** 手机号值对象规则（中国大陆 11 位）。 */
object PhoneNumber {

    private val PATTERN = Regex("^1[3-9]\\d{9}$")

    @JvmStatic
    fun isValid(raw: String?): Boolean = raw != null && PATTERN.matches(raw)

    /** 校验并原样返回（不 trim：短信验证码发送等入口按原始入参校验）。 */
    @JvmStatic
    fun requireValid(raw: String?): String {
        if (!isValid(raw)) {
            throw DomainException.validation(1002, "手机号格式不正确")
        }
        return raw!!
    }

    /** 脱敏日志展示：`138****8000`。 */
    @JvmStatic
    fun mask(raw: String?): String {
        if (raw == null || raw.length < 7) {
            return "***"
        }
        return raw.substring(0, 3) + "****" + raw.substring(raw.length - 4)
    }
}
