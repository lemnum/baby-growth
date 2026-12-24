package io.github.lemnum.growth.common.domain.family

import io.github.lemnum.growth.common.domain.shared.DomainException

/**
 * 备注的统一口径：成员备注（V19）与邀请时预填的备注（V28）必须是同一套规则。
 *
 * <p>规则只有两条：
 * - 空白归一成 `null`——"没备注"只有一种表示，前端判 null 就够；
 * - 最长 [MAX_LENGTH] 个字，超了直接 400/1020，**不静默截断**——
 *   截到一半的备注（"外婆家的二"）用户看不懂是被改了还是没保存。
 *
 * <p>写在两处必然漂移（邀请时能填 30 字、进成员后却改不回去），所以收敛到这一份领域规则。
 */
object RemarkRules {

    /** 备注长度上限。成员卡片一行放得下，不会再截断显示，所以超了直接拒。 */
    const val MAX_LENGTH: Int = 20

    /** 归一化 + 校验长度；返回 `null` 表示清除 / 没填。 */
    @JvmStatic
    fun normalizeAndValidate(remark: String?): String? {
        val normalized = normalize(remark) ?: return null
        if (normalized.length > MAX_LENGTH) {
            throw DomainException(1020, "备注最多 $MAX_LENGTH 个字")
        }
        return normalized
    }

    /** 只归一化（不校验）：给已经过校验的入口复用，或需要单独判断空白的场景。 */
    @JvmStatic
    fun normalize(remark: String?): String? {
        if (remark == null) {
            return null
        }
        val trimmed = remark.trim()
        return if (trimmed.isEmpty()) null else trimmed
    }
}
