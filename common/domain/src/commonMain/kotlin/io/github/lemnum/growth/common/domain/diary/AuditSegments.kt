package io.github.lemnum.growth.common.domain.diary

/**
 * 审核三段（标题 / 正文 / 人工）的状态与"下一步"推导。
 *
 * <p>**分段回填**（编辑时哪一段要重审）：
 * - 改完是空的 → `pass`（没内容可审，不该占一个待审位）；
 * - 内容没变 → 原样保留上次结论（含 `reject`），不重审——只改正文却把标题再送一遍是浪费；
 * - 内容变了 → 打回 `auditing`。
 *
 * <p>**总状态推导**：任一段 `reject`（含挂着的图片）→ `reject`；否则任一段 `auditing` → `auditing`；
 * 全 `pass` 才是 `pass`。驳回原因按 标题 → 正文 → 第一张违规图 的顺序取第一条。
 */
data class AuditSegments(
    val titleStatus: String?,
    val titleReason: String?,
    val textStatus: String?,
    val textReason: String?,
    val manualStatus: String?,
    val manualReason: String?,
) {
    companion object {
        const val PASS = "pass"
        const val AUDITING = "auditing"
        const val REJECT = "reject"
        const val NONE = "none"

        @JvmStatic
        fun initial(title: String?, text: String?): AuditSegments {
            val titleStatus = if (title == null) PASS else AUDITING
            val textStatus = if (text == null) PASS else AUDITING
            return AuditSegments(titleStatus, null, textStatus, null, NONE, null)
        }

        /** 单段下一次状态：空→pass；未变→保留原状态（原为 null 按 pass）；变了→auditing。 */
        @JvmStatic
        fun nextSegmentStatus(oldValue: String?, oldStatus: String?, newValue: String?): String {
            if (newValue == null) {
                return PASS
            }
            if (newValue == oldValue) {
                return oldStatus ?: PASS
            }
            return AUDITING
        }

        /**
         * 由三段机器状态 + 正常状态图片的审核结果推导总状态。
         *
         * @param imageStatuses     挂在日记上且 {@code status='normal'} 的图片审核状态，按 sort_no 升序
         * @param imageRejectReason 第一张被驳回图片的原因（无则 null）
         */
        @JvmStatic
        fun overall(
            titleStatus: String?,
            titleReason: String?,
            textStatus: String?,
            textReason: String?,
            imageStatuses: List<String>,
            imageRejectReason: String?,
        ): AuditOutcome {
            val imageRejected = imageStatuses.any { it == REJECT }
            if (titleStatus == REJECT || textStatus == REJECT || imageRejected) {
                val reason = when {
                    titleStatus == REJECT -> titleReason
                    textStatus == REJECT -> textReason
                    else -> imageRejectReason
                }
                return AuditOutcome(REJECT, reason)
            }
            if (titleStatus == AUDITING || textStatus == AUDITING || imageStatuses.any { it == AUDITING }) {
                return AuditOutcome(AUDITING, null)
            }
            return AuditOutcome(PASS, null)
        }
    }
}

/** 总审核状态推导结果。 */
data class AuditOutcome(val status: String, val rejectReason: String?)
