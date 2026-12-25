package io.github.lemnum.growth.common.domain.family

import io.github.lemnum.growth.common.domain.shared.CivilDay
import io.github.lemnum.growth.common.domain.shared.DomainException

/**
 * 宝宝档案的领域规则：姓名、生日、性别。
 *
 * <p>新增（`FamilyService.addChild`）与编辑（`ChildProfileService.update`）必须共用同一套
 * 归一与校验，否则必然出现"新增能拦住、编辑放过去"的漂移。
 */
object ChildProfileRules {

    const val NAME_MAX_LENGTH: Int = 12

    /** 姓名：去空白后 1–12 字。 */
    @JvmStatic
    fun requireName(raw: String?): String {
        val trimmed = raw?.trim() ?: ""
        if (trimmed.isEmpty() || trimmed.length > NAME_MAX_LENGTH) {
            throw DomainException.validation(1006, "宝宝姓名需为 1-12 个字")
        }
        return trimmed
    }

    /**
     * 生日：`YYYY-MM-DD`，不接受未来日期。
     *
     * @param today 当前本地日（由调用方从注入时钟换算，领域层不读系统时钟）
     */
    @JvmStatic
    fun normalizeBirthday(raw: String?, today: CivilDay): String {
        if (raw == null || raw.isBlank()) {
            throw DomainException.validation(1007, "请填写宝宝生日")
        }
        val value = raw.trim()
        val day = CivilDay.parse(value)
            ?: throw DomainException.validation(1007, "生日格式应为 YYYY-MM-DD")
        if (day.isAfter(today)) {
            throw DomainException.validation(1007, "生日不能晚于今天")
        }
        return value
    }

    /** 性别：只认 `male` / `female`，其余（含 null）一律 `unknown`。 */
    @JvmStatic
    fun normalizeGender(raw: String?): String {
        if (raw == null || raw.isBlank()) {
            return "unknown"
        }
        return when (raw.trim().lowercase()) {
            "male" -> "male"
            "female" -> "female"
            else -> "unknown"
        }
    }
}
