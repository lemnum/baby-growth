package io.github.lemnum.growth.common.domain.diary

import io.github.lemnum.growth.common.domain.shared.DomainException

/** 编辑结果：写库需要的最终值与"哪些段要重审 / 人工结论是否清空"的决定。 */
data class DiaryEditDecision(
    val content: DiaryContent,
    val place: DiaryPlace?,
    val postTime: Long,
    val imageCount: Int,
    val clearManualAudit: Boolean,
    val titleStatus: String,
    val textStatus: String,
    val titleChanged: Boolean,
    val textChanged: Boolean,
)

/**
 * 日记聚合根：内容值对象、审核分段规则、编辑权限与"人工结论清空"判定的唯一归属。
 *
 * <p>**生命周期**：新建 = [draft]（待审，标题/正文空段直接 pass）→ 落库后 [markPersisted]；
 * 编辑走 [edit] 产出 [DiaryEditDecision]，持久化（内容更新、换图、关联宝宝）仍由用例层
 * 在同一事务里完成；回收站（软删/恢复）的规则在 [DiaryRecycleBin]。
 *
 * <p>**为什么图片集合的"人工结论清空"判断在这里**：它同时依赖"文本是否真变了"与
 * "图片集合是否引入了新图"，两件事分在服务两处写，迟早出现"只调了顺序却把人工通过清掉"
 * 或"新增了图却没重审"。判定需要调用方给出当前图片 id 与下一组图片 id——聚合不碰文件表。
 *
 * <p>聚合不持久化自己：仓储实现把 [DiaryEditDecision] 翻译成带 CAS 的 UPDATE；
 * 事件只做进程内同步钩子（[events] 由用例层取出消费，重建清空）。
 */
class Diary private constructor(
    id: Long,
    val familyId: Long,
    val authorUserId: Long,
    val content: DiaryContent,
    val place: DiaryPlace?,
    val postTime: Long,
    val editCount: Int,
    val imageCount: Int,
    val segments: AuditSegments,
    val auditStatus: String,
) {
    var id: Long = id
        private set

    private val events = mutableListOf<DiaryEvent>()

    companion object {
        const val MAX_IMAGES = DiaryContent.MAX_IMAGES

        /** 新建草稿：先写待审（`auditing`），空段直接 `pass`（没写东西就没有"没过"这回事）。 */
        @JvmStatic
        fun draft(
            familyId: Long,
            authorUserId: Long,
            content: DiaryContent,
            place: DiaryPlace?,
            postTime: Long,
            imageCount: Int,
        ): Diary = Diary(
            0L,
            familyId,
            authorUserId,
            content,
            place,
            postTime,
            0,
            imageCount,
            AuditSegments.initial(content.title, content.text),
            DiaryAuditStatus.AUDITING,
        )

        /** 从持久化行重建（清空事件，不产生写副作用）。 */
        @JvmStatic
        fun reconstruct(
            id: Long,
            familyId: Long,
            authorUserId: Long,
            content: DiaryContent,
            place: DiaryPlace?,
            postTime: Long,
            editCount: Int,
            imageCount: Int,
            segments: AuditSegments,
            auditStatus: String,
        ): Diary = Diary(id, familyId, authorUserId, content, place, postTime, editCount, imageCount,
            segments, auditStatus)

        /**
         * 业务时间归一化：不传（null / <=0）用 [fallback]；晚于 [now] 抛 1012。
         *
         * <p>发布时 fallback 是"现在"，编辑时是原值——编辑一段旧文字不该把日期刷成今天。
         * 早于生日不拦：补录孕期的、或日期记岔了改回来都是合法输入。
         */
        @JvmStatic
        fun resolvePostTime(fallback: Long, requested: Long?, now: Long): Long {
            if (requested == null || requested <= 0L) {
                return fallback
            }
            if (requested > now) {
                throw DomainException.validation(1012, "发布时间不能晚于当前时间")
            }
            return requested
        }
    }

    /** 落库后回填行号并记录发布事件（通知/审计的进程内钩子从这里取）。 */
    fun markPersisted(diaryId: Long, now: Long) {
        this.id = diaryId
        events.add(DiaryPublished(now, diaryId, familyId, authorUserId))
    }

    /** 详情页"能否编辑"：本人 + 非审核中（家庭可写在 [DiaryAccessPolicy.canEdit] 由调用方叠加）。 */
    fun isEditableBy(actorUserId: Long): Boolean = authorUserId == actorUserId && !DiaryAuditStatus.isAuditing(auditStatus)

    /** 写接口的编辑准入：非作者 3007，审核中 5003（与详情页标位同一套状态判断）。 */
    fun assertEditableBy(actorUserId: Long) {
        if (authorUserId != actorUserId) {
            throw DomainException.forbidden(3007, "只有作者本人可以编辑这条记录")
        }
        if (DiaryAuditStatus.isAuditing(auditStatus)) {
            throw DomainException.conflict(5003, "这条记录正在审核，请稍后再试")
        }
    }

    /**
     * 编辑：标题、正文、图片集合、业务时间、地点整包替换。
     *
     * <p>`nextImageIds == null` 表示图片不动（只改文字）；`[]` 表示图全删。
     * 人工结论的清空规则：
     * - 图片不动：只因文本**真变了**而清；
     * - 图片动了且已人工通过：只因"新增了图片"或文本改动而清（纯调顺序、删图不清）；
     * - 图片动了且未人工通过：集合一变就清，让作者改完能重新进审核队列。
     *
     * <p>未变的段保留原结论（含 `reject`），变的段打回 `auditing`；空段 `pass`。
     */
    fun edit(
        actorUserId: Long,
        rawTitle: String?,
        rawText: String?,
        nextImageIds: List<Long>?,
        rawPostTime: Long?,
        placeInput: DiaryPlaceInput?,
        currentImageIds: List<Long>,
        now: Long,
    ): DiaryEditDecision {
        assertEditableBy(actorUserId)
        val nextImageCount = if (nextImageIds == null) imageCount else nextImageIds.size
        val nextContent = DiaryContent.of(rawTitle, rawText, nextImageCount)
        val nextPostTime = resolvePostTime(postTime, rawPostTime, now)
        val nextPlace = DiaryPlace.normalize(placeInput)

        val titleChanged = nextContent.title != content.title
        val textChanged = nextContent.text != content.text
        val manualPassed = segments.manualStatus == AuditSegments.PASS

        val clearManualAudit: Boolean
        if (nextImageIds == null) {
            clearManualAudit = titleChanged || textChanged
        } else {
            val currentIds = currentImageIds.toSet()
            val nextIds = nextImageIds.toSet()
            val hasNewImage = nextImageIds.any { it !in currentIds }
            val imagesSetChanged = hasNewImage || currentImageIds.any { it !in nextIds }
            clearManualAudit = titleChanged || textChanged
                || (if (manualPassed) hasNewImage else imagesSetChanged)
        }

        val nextTitleStatus = AuditSegments.nextSegmentStatus(content.title, segments.titleStatus, nextContent.title)
        val nextTextStatus = AuditSegments.nextSegmentStatus(content.text, segments.textStatus, nextContent.text)
        events.add(DiaryEdited(now, id, titleChanged, textChanged))
        return DiaryEditDecision(
            content = nextContent,
            place = nextPlace,
            postTime = nextPostTime,
            imageCount = nextImageCount,
            clearManualAudit = clearManualAudit,
            titleStatus = nextTitleStatus,
            textStatus = nextTextStatus,
            titleChanged = titleChanged,
            textChanged = textChanged,
        )
    }

    /** 本次聚合生命周期内记录的事件（发布/编辑）。 */
    fun events(): List<DiaryEvent> = events.toList()

    fun drainEvents(): List<DiaryEvent> {
        val drained = events.toList()
        events.clear()
        return drained
    }
}

/**
 * 回收站规则：保留期下限、到期时刻、恢复期限与"纯图日记图已全清理"判定。
 *
 * <p>保留期是**删除那一刻算好的快照**（`purge_at` 落库）：管理员把保留期从 30 天改成 7 天，
 * 不能让已在回收站里的记录瞬间不可恢复。
 */
object DiaryRecycleBin {

    const val DAY_MILLIS: Long = 24 * 3600_000L
    const val DEFAULT_RETENTION_DAYS: Int = 30
    const val MIN_RETENTION_DAYS: Int = 7

    /** 配置值（可能为 null）归一到合法天数：低于 7 天按 7 天（保留 1 天等于没有回收站）。 */
    @JvmStatic
    fun retentionDays(configured: Int?): Int =
        if (configured == null) DEFAULT_RETENTION_DAYS else maxOf(MIN_RETENTION_DAYS, configured)

    /** 删除时刻算出的到期时刻：日记与图片共用同一个值，避免"日记能恢复、图已过期"。 */
    @JvmStatic
    fun purgeAt(now: Long, retentionDays: Int): Long = now + retentionDays * DAY_MILLIS

    /** 恢复期限：到期（`purge_at <= now`）→ 1019。 */
    @JvmStatic
    fun requireWithinPeriod(purgeAt: Long, now: Long) {
        if (purgeAt <= now) {
            throw DomainException.validation(1019, "已超过恢复期限，无法恢复")
        }
    }

    /**
     * 纯图日记（没有标题也没有正文）如果图已经全被清理，恢复出来就是一条空记录 → 3009。
     * 抛在事务里，日记行与图片恢复一起回滚，不留半条记录。
     */
    @JvmStatic
    fun requireRestorableContent(title: String?, text: String?, imageCount: Int, missingImages: Int) {
        val noText = title.isNullOrBlank() && text.isNullOrBlank()
        if (noText && imageCount > 0 && missingImages >= imageCount) {
            throw DomainException.forbidden(3009, "图片已过期，这条记录无法恢复")
        }
    }
}
