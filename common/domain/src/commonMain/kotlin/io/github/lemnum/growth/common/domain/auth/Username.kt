package io.github.lemnum.growth.common.domain.auth

import io.github.lemnum.growth.common.domain.shared.DomainException

/**
 * 用户名值对象规则：小写字母、数字、下划线，4–20 位。
 *
 * <p>大写不允许：用户名是别人用来找你（家庭邀请）的标识，大小写混排会让"找错人"。
 * 归一化统一转小写再去校验。
 */
object Username {

    const val MIN_LENGTH: Int = 4
    const val MAX_LENGTH: Int = 20

    private val PATTERN = Regex("^[a-z0-9_]{4,20}$")

    @JvmStatic
    fun normalizeAndValidate(raw: String?): String {
        val normalized = raw?.trim()?.lowercase() ?: ""
        if (!PATTERN.matches(normalized)) {
            throw DomainException.validation(1032, "用户名需 4–20 位，只能用小写字母、数字和下划线")
        }
        return normalized
    }
}
