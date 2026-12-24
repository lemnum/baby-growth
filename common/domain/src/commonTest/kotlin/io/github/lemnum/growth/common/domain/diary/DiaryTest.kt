package io.github.lemnum.growth.common.domain.diary

import io.github.lemnum.growth.common.domain.family.MemberActor
import io.github.lemnum.growth.common.domain.shared.DomainErrorKind
import io.github.lemnum.growth.common.domain.shared.DomainException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DiaryTest {

    private val now = 1_800_000_000_000L

    private fun fail(block: () -> Unit): DomainException = assertFailsWith<DomainException> { block() }

    private fun draft(
        title: String? = "今天会走路了",
        text: String? = "第一步",
        imageCount: Int = 1,
    ): Diary = Diary.draft(7L, 11L, DiaryContent.of(title, text, imageCount),
        DiaryPlaceInput("家", null, 30.0, 120.0).let(DiaryPlace::normalize), now - 1000, imageCount)

    private fun withState(
        auditStatus: String = "pass",
        titleStatus: String? = "pass",
        textStatus: String? = "pass",
        manualStatus: String? = "none",
        title: String? = "标题",
        text: String? = "正文",
        imageCount: Int = 2,
    ): Diary = Diary.reconstruct(5L, 7L, 11L, DiaryContent(title, text), null, now - 500, 1,
        imageCount, AuditSegments(titleStatus, null, textStatus, null, manualStatus, null), auditStatus)

    // ------------------------------------------------------------------ 内容值对象

    @Test
    fun contentRequiresAnyFirstThenLength() {
        assertEquals(1008, fail { DiaryContent.of("  ", " \n", 0) }.code)
        assertEquals("标题、正文、图片至少填一项", fail { DiaryContent.of(null, null, 0) }.message)
        val ex = fail { DiaryContent.of("标".repeat(61), null, 1) }
        assertEquals(1009, ex.code)
        assertEquals("标题最多 60 个字", ex.message)
        assertEquals("正文最多 2000 个字", fail { DiaryContent.of(null, "文".repeat(2001), 0) }.message)
        val ok = DiaryContent.of("  t ", "  ", 1)
        assertEquals("t", ok.title)
        assertNull(ok.text)
        assertEquals("t".repeat(60).length, DiaryContent.of("t".repeat(60), null, 0).title!!.length)
    }

    @Test
    fun fileIdsNormalization() {
        assertEquals(emptyList(), DiaryContent.normalizeFileIds(null))
        assertEquals(emptyList(), DiaryContent.normalizeFileIds(emptyList()))
        assertEquals(listOf(3L, 4L), DiaryContent.normalizeFileIds(listOf(3L, 4L)))
        assertEquals(1011, fail { DiaryContent.normalizeFileIds((1L..10L).toList()) }.code)
        assertEquals("最多上传 9 张图片", fail { DiaryContent.normalizeFileIds((1L..10L).toList()) }.message)
        assertEquals(1000, fail { DiaryContent.normalizeFileIds(listOf(1L, 0L)) }.code)
        assertEquals(1000, fail { DiaryContent.normalizeFileIds(listOf(1L, null)) }.code)
        assertEquals(1018, fail { DiaryContent.normalizeFileIds(listOf(2L, 2L)) }.code)
        assertEquals("同一张图片不能重复添加", fail { DiaryContent.normalizeFileIds(listOf(2L, 2L)) }.message)
    }

    // ------------------------------------------------------------------ 地点值对象

    @Test
    fun placeNormalization() {
        assertNull(DiaryPlace.normalize(null))
        assertNull(DiaryPlace.normalize(DiaryPlaceInput(" ", null, null, null)))
        val fromAddress = DiaryPlace.normalize(DiaryPlaceInput(null, " 杭州 ", 30.0, 120.0))!!
        assertEquals("杭州", fromAddress.name)
        assertEquals("杭州", fromAddress.address)
        val ex = fail { DiaryPlace.normalize(DiaryPlaceInput(null, null, 30.0, 120.0)) }
        assertEquals(1000, ex.code)
        assertEquals("地点名称不能为空", ex.message)
        assertEquals("地点名称最多 100 个字",
            fail { DiaryPlace.normalize(DiaryPlaceInput("名".repeat(101), null, 1.0, 1.0)) }.message)
        assertEquals("地点地址最多 200 个字",
            fail { DiaryPlace.normalize(DiaryPlaceInput("家", "址".repeat(201), 1.0, 1.0)) }.message)
        assertEquals("地点坐标不合法",
            fail { DiaryPlace.normalize(DiaryPlaceInput("家", null, 30.0, null)) }.message)
        assertEquals("地点坐标不合法",
            fail { DiaryPlace.normalize(DiaryPlaceInput("家", null, 90.1, 120.0)) }.message)
        assertEquals("地点坐标不合法",
            fail { DiaryPlace.normalize(DiaryPlaceInput("家", null, 30.0, -180.1)) }.message)
        assertEquals("地点坐标不合法",
            fail { DiaryPlace.normalize(DiaryPlaceInput("家", null, Double.NaN, 120.0)) }.message)
    }

    // ------------------------------------------------------------------ 审核分段

    @Test
    fun nextSegmentStatusMatrix() {
        assertEquals("pass", AuditSegments.nextSegmentStatus("旧", "reject", null))
        assertEquals("reject", AuditSegments.nextSegmentStatus("同", "reject", "同"))
        assertEquals("pass", AuditSegments.nextSegmentStatus("同", null, "同"))
        assertEquals("auditing", AuditSegments.nextSegmentStatus("旧", "pass", "新"))
        assertEquals("auditing", AuditSegments.nextSegmentStatus(null, "pass", "新"))
    }

    @Test
    fun overallDerivationPrioritizesRejectThenAuditing() {
        val rejectTitle = AuditSegments.overall("reject", "标题违规", "reject", "正文违规",
            listOf("reject"), "图违规")
        assertEquals(AuditOutcome("reject", "标题违规"), rejectTitle)
        assertEquals(AuditOutcome("reject", "正文违规"),
            AuditSegments.overall("pass", null, "reject", "正文违规", listOf("reject"), "图违规"))
        assertEquals(AuditOutcome("reject", "图违规"),
            AuditSegments.overall("pass", null, "pass", null, listOf("pass", "reject"), "图违规"))
        assertEquals(AuditOutcome("auditing", null),
            AuditSegments.overall("auditing", null, "pass", null, emptyList(), null))
        assertEquals(AuditOutcome("auditing", null),
            AuditSegments.overall("pass", null, "pass", null, listOf("auditing"), null))
        assertEquals(AuditOutcome("pass", null),
            AuditSegments.overall("pass", null, "pass", null, listOf("pass"), null))
    }

    @Test
    fun initialSegmentsPassEmptySides() {
        val both = AuditSegments.initial("标题", "正文")
        assertEquals("auditing", both.titleStatus)
        assertEquals("auditing", both.textStatus)
        assertEquals("none", both.manualStatus)
        val onlyImage = AuditSegments.initial(null, null)
        assertEquals("pass", onlyImage.titleStatus)
        assertEquals("pass", onlyImage.textStatus)
    }

    // ------------------------------------------------------------------ 草稿与事件

    @Test
    fun draftStartsAuditingAndPublishesEvent() {
        val d = draft()
        assertEquals("auditing", d.auditStatus)
        assertEquals(0L, d.id)
        assertTrue(d.events().isEmpty())
        d.markPersisted(99L, now)
        assertEquals(99L, d.id)
        val event = d.events().single() as DiaryPublished
        assertEquals(99L, event.diaryId)
        assertEquals(7L, event.familyId)
        assertEquals(11L, event.authorUserId)
        assertEquals(now, event.occurredAt)
        assertEquals(1, d.drainEvents().size)
        assertTrue(d.events().isEmpty())
    }

    // ------------------------------------------------------------------ 编辑

    @Test
    fun editGuardsAuthorAndAuditing() {
        val d = withState()
        val ex = fail { d.assertEditableBy(12L) }
        assertEquals(3007, ex.code)
        assertEquals(DomainErrorKind.FORBIDDEN, ex.kind)
        assertEquals("只有作者本人可以编辑这条记录", ex.message)

        val auditing = withState(auditStatus = "auditing", titleStatus = "auditing")
        val ex2 = fail { auditing.assertEditableBy(11L) }
        assertEquals(5003, ex2.code)
        assertEquals(DomainErrorKind.CONFLICT, ex2.kind)
        assertEquals("这条记录正在审核，请稍后再试", ex2.message)
    }

    @Test
    fun editReauditsOnlyChangedSegments() {
        // 标题上次被驳回、正文 pass：只改正文 → 标题保留 reject，正文打回 auditing
        val d = withState(titleStatus = "reject", textStatus = "pass")
        val decision = d.edit(11L, "标题", "新正文", null, null, null, emptyList(), now)
        assertEquals("reject", decision.titleStatus)
        assertEquals("auditing", decision.textStatus)
        assertFalse(decision.titleChanged)
        assertTrue(decision.textChanged)
        assertEquals("新正文", decision.content.text)
        assertNull(decision.place)
        assertEquals(now - 500, decision.postTime)
        assertTrue(d.events().single() is DiaryEdited)
    }

    @Test
    fun editClearsManualAuditOnlyWhenNewContentIntroduced() {
        // 人工通过 + 图片只调顺序：不清人工结论
        val reorder = withState(manualStatus = "pass", imageCount = 2)
            .edit(11L, "标题", "正文", listOf(9L, 8L), null, null, listOf(8L, 9L), now)
        assertFalse(reorder.clearManualAudit)
        // 人工通过 + 新增图片：清
        val addImage = withState(manualStatus = "pass", imageCount = 2)
            .edit(11L, "标题", "正文", listOf(8L, 9L, 10L), null, null, listOf(8L, 9L), now)
        assertTrue(addImage.clearManualAudit)
        // 人工通过 + 只删图：不清
        val removeImage = withState(manualStatus = "pass", imageCount = 2)
            .edit(11L, "标题", "正文", listOf(8L), null, null, listOf(8L, 9L), now)
        assertFalse(removeImage.clearManualAudit)
        // 未人工通过 + 只调顺序：集合没变 → 不清
        val reorderNone = withState(manualStatus = "none", imageCount = 2)
            .edit(11L, "标题", "正文", listOf(9L, 8L), null, null, listOf(8L, 9L), now)
        assertFalse(reorderNone.clearManualAudit)
        // 未人工通过 + 删图：集合变了 → 清（让作者改完能重新进审核队列）
        val removeNone = withState(manualStatus = "none", imageCount = 2)
            .edit(11L, "标题", "正文", listOf(8L), null, null, listOf(8L, 9L), now)
        assertTrue(removeNone.clearManualAudit)
        // 未人工通过 + 集合没变：不清
        val sameSet = withState(manualStatus = "none", imageCount = 2)
            .edit(11L, "标题", "正文", listOf(8L, 9L), null, null, listOf(8L, 9L), now)
        assertFalse(sameSet.clearManualAudit)
        // 图片不动 + 只改地点：不清；改标题：清
        val onlyPlace = withState(manualStatus = "pass").edit(11L, "标题", "正文", null, null,
            DiaryPlaceInput("公园", null, 30.0, 120.0), emptyList(), now)
        assertFalse(onlyPlace.clearManualAudit)
        assertEquals("公园", onlyPlace.place!!.name)
        val titleChanged = withState(manualStatus = "pass")
            .edit(11L, "新标题", "正文", null, null, null, emptyList(), now)
        assertTrue(titleChanged.clearManualAudit)
    }

    @Test
    fun editValidatesContentAndPostTime() {
        val d = withState(imageCount = 0)
        // 删光唯一内容 → 1008
        assertEquals(1008, fail { d.edit(11L, null, null, null, null, null, emptyList(), now) }.code)
        // 图片整组清空后文字也都空（nextImageIds=[] → nextImageCount=0）
        val withImg = withState(imageCount = 2)
        assertEquals(1008, fail { withImg.edit(11L, null, null, emptyList(), null, null,
            listOf(8L, 9L), now) }.code)
        assertEquals("发布时间不能晚于当前时间",
            fail { d.edit(11L, "标题", "正文", null, now + 1, null, emptyList(), now) }.message)
        assertEquals("发布时间不能晚于当前时间", fail {
            d.edit(11L, "标题", "正文", null, now + 1, null, emptyList(), now)
        }.let { it.message })
        // postTime <= 0 沿用原值
        val kept = d.edit(11L, "标题", "正文", null, 0L, null, emptyList(), now)
        assertEquals(now - 500, kept.postTime)
        // 标题长度
        assertEquals(1009, fail { d.edit(11L, "标".repeat(61), "正文", null, null, null,
            emptyList(), now) }.code)
    }

    // ------------------------------------------------------------------ 回收站

    @Test
    fun recycleBinRules() {
        assertEquals(30, DiaryRecycleBin.retentionDays(null))
        assertEquals(7, DiaryRecycleBin.retentionDays(5))
        assertEquals(7, DiaryRecycleBin.retentionDays(-1))
        assertEquals(45, DiaryRecycleBin.retentionDays(45))
        assertEquals(now + 30 * DiaryRecycleBin.DAY_MILLIS, DiaryRecycleBin.purgeAt(now, 30))

        DiaryRecycleBin.requireWithinPeriod(now + 1, now)
        val expired = fail { DiaryRecycleBin.requireWithinPeriod(now, now) }
        assertEquals(1019, expired.code)
        assertEquals("已超过恢复期限，无法恢复", expired.message)

        DiaryRecycleBin.requireRestorableContent("标题", null, 2, 2)
        DiaryRecycleBin.requireRestorableContent(null, null, 2, 1)
        DiaryRecycleBin.requireRestorableContent(null, null, 0, 0)
        val gone = fail { DiaryRecycleBin.requireRestorableContent(" ", null, 2, 2) }
        assertEquals(3009, gone.code)
        assertEquals(DomainErrorKind.FORBIDDEN, gone.kind)
        assertEquals("图片已过期，这条记录无法恢复", gone.message)
    }

    // ------------------------------------------------------------------ 权限

    @Test
    fun accessPolicyMatrix() {
        val owner = MemberActor(1L, 1L, "owner", true, true)
        val parent = MemberActor(2L, 11L, "parent", false, true)
        val frozen = MemberActor(1L, 1L, "owner", true, false)

        assertTrue(DiaryAccessPolicy.canEdit(11L, 11L, parent, false))
        assertFalse(DiaryAccessPolicy.canEdit(11L, 11L, parent, true))     // 审核中
        assertFalse(DiaryAccessPolicy.canEdit(11L, 12L, parent, false))    // 非本人
        assertFalse(DiaryAccessPolicy.canEdit(11L, 11L, frozen, false))    // 家庭不可写

        assertTrue(DiaryAccessPolicy.canModify(99L, 1L, owner, false))      // 创建者删别人的
        assertTrue(DiaryAccessPolicy.canModify(11L, 11L, parent, true))     // 本人 + 开关允许
        assertFalse(DiaryAccessPolicy.canModify(11L, 11L, parent, false))   // 开关关闭
        assertFalse(DiaryAccessPolicy.canModify(11L, 12L, parent, true))    // 非本人也非创建者
        assertFalse(DiaryAccessPolicy.canModify(99L, 1L, frozen, true))     // 冻结家庭只读
    }
}
