package io.github.lemnum.growth.common.domain.diary

import io.github.lemnum.growth.common.domain.shared.DomainException

/**
 * 日记内容值对象：标题与正文的 trim 归一与长度约束（图片顺序由应用层按 `fileIds` 传入）。
 *
 * <p>三条顺序敏感的规则（与对外错误码逐条对应）：
 * 1. 至少一项（标题 / 正文 / 图片）→ 1008；
 * 2. 标题 ≤ 60 → 1009；正文 ≤ 2000 → 1010；
 * 3. 图片列表：≤ 9 张（1011）、非正数/空值（1000）、重复（1018）。
 *
 * <p>**【至少一项必填】先于长度校验**：一条"标题超长、但正文和图片都空"的请求报 1008，
 * 因为用户第一时间更关心"我什么都没写"而不是"标题多了几个字"。
 */
data class DiaryContent(val title: String?, val text: String?) {

    companion object {
        const val MAX_TITLE = 60
        const val MAX_TEXT = 2000
        const val MAX_IMAGES = 9

        private fun trimToNull(value: String?): String? {
            if (value == null) return null
            val trimmed = value.trim()
            return if (trimmed.isEmpty()) null else trimmed
        }

        /** 归一化并校验：空/空白视为"没写"；业务码与文案沿用现有契约。 */
        @JvmStatic
        fun of(rawTitle: String?, rawText: String?, imageCount: Int): DiaryContent {
            val title = trimToNull(rawTitle)
            val text = trimToNull(rawText)
            if (title == null && text == null && imageCount == 0) {
                throw DomainException.validation(1008, "标题、正文、图片至少填一项")
            }
            if (title != null && title.length > MAX_TITLE) {
                throw DomainException.validation(1009, "标题最多 $MAX_TITLE 个字")
            }
            if (text != null && text.length > MAX_TEXT) {
                throw DomainException.validation(1010, "正文最多 $MAX_TEXT 个字")
            }
            return DiaryContent(title, text)
        }

        /**
         * 图片 ID 列表归一化：null / 空 → 空列表；超 9 张 1011；非正数/空值 1000；重复 1018。
         *
         * <p>重复 ID 单独报 1018 而不是让它撞唯一索引：撞索引会翻成"未预期异常"（9000），
         * 前端只能看到一个通用错误，排查时还得翻日志才知道是前端把图传重了。
         */
        @JvmStatic
        fun normalizeFileIds(fileIds: List<Long?>?): List<Long> {
            if (fileIds == null || fileIds.isEmpty()) {
                return emptyList()
            }
            if (fileIds.size > MAX_IMAGES) {
                throw DomainException.validation(1011, "最多上传 $MAX_IMAGES 张图片")
            }
            val seen = HashSet<Long>(fileIds.size)
            val result = ArrayList<Long>(fileIds.size)
            for (fileId in fileIds) {
                if (fileId == null || fileId <= 0L) {
                    throw DomainException.validation(1000, "图片参数不合法")
                }
                if (!seen.add(fileId)) {
                    throw DomainException.validation(1018, "同一张图片不能重复添加")
                }
                result.add(fileId)
            }
            return result
        }
    }
}
