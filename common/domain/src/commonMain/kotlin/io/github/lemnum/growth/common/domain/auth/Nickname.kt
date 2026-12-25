package io.github.lemnum.growth.common.domain.auth

import io.github.lemnum.growth.common.domain.shared.DomainException

/** 昵称值对象规则：去空白后 1–20 字（敏感词校验由应用层按热更新词表追加）。 */
object Nickname {

    const val MAX_LENGTH: Int = 20

    @JvmStatic
    fun normalizeAndValidate(raw: String?): String {
        val trimmed = raw?.trim() ?: ""
        if (trimmed.isEmpty()) {
            throw DomainException.validation(1033, "昵称不能为空")
        }
        if (trimmed.length > MAX_LENGTH) {
            throw DomainException.validation(1033, "昵称最多 $MAX_LENGTH 个字")
        }
        return trimmed
    }
}
