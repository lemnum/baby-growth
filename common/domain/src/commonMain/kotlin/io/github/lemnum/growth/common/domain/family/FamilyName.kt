package io.github.lemnum.growth.common.domain.family

import io.github.lemnum.growth.common.domain.shared.DomainException

/**
 * 家庭名称值对象规则：去空白后 1–20 字。
 *
 * <p>敏感词校验依赖可热更新的本地词表（`SensitiveWordGuard`），属于外部配置，
 * 由应用层在归一化之后追加调用——领域层只守住"长度与必填"这条稳定不变量。
 */
object FamilyName {

    const val MAX_LENGTH: Int = 20

    /** 归一化 + 校验；返回去空白后的家庭名。 */
    @JvmStatic
    fun normalizeAndValidate(raw: String?): String {
        val trimmed = raw?.trim() ?: ""
        if (trimmed.isEmpty() || trimmed.length > MAX_LENGTH) {
            throw DomainException.validation(1005, "家庭名称需为 1-20 个字")
        }
        return trimmed
    }
}
