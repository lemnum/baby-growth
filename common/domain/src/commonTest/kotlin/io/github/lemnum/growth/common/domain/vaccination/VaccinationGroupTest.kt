package io.github.lemnum.growth.common.domain.vaccination

import io.github.lemnum.growth.common.domain.shared.CivilDay
import io.github.lemnum.growth.common.domain.shared.DomainErrorKind
import io.github.lemnum.growth.common.domain.shared.DomainException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class VaccinationGroupTest {

    private val today = CivilDay.parse("2026-12-25")!!
    private val birthday = CivilDay.parse("2025-06-01")!!

    private fun entry(
        itemId: Long,
        doseNo: Int,
        status: String = "pending",
        source: String = "manual",
        plannedOn: String? = null,
        offsetDays: Int = 0,
        doseAgeMonth: Int? = 6,
        vaccinatedOn: String? = null,
        title: String = "五联疫苗",
        skipReason: String? = null,
    ) = VaccineDoseEntry(itemId, doseNo, status, source, title, plannedOn, offsetDays,
        doseAgeMonth, vaccinatedOn, null, null, skipReason)

    private fun group(vararg entries: VaccineDoseEntry) =
        VaccinationGroup.reconstruct(1L, 2L, "grp_1", birthday, entries.toList())

    private fun failure(block: () -> Unit): DomainException =
        assertFailsWith<DomainException> { block() }

    // ------------------------------------------------------------------ markDone

    @Test
    fun markDoneRequiresPreviousDosesHandled() {
        val g = group(entry(10, 1), entry(11, 2), entry(12, 3))
        val ex = failure { g.markDone(12, "2026-12-20", null, null, 9, today, 1000) }
        assertEquals(1057, ex.code)
        assertEquals("请先记录第 1 剂的接种情况", ex.message)
        val block = ex.data as VaccinationOrderBlock
        assertEquals(VaccinationGapInfo(10, 1, "五联疫苗"), block.firstGap)
        assertTrue(g.mutations().isEmpty())
    }

    @Test
    fun skippedCountsAsHandled() {
        val g = group(entry(10, 1, status = "skipped", skipReason = "过敏"),
            entry(11, 2, status = "pending"))
        g.markDone(11, "2026-12-20", "社区医院", "  ", 9, today, 1000)
        val dose = g.entryOf(11)!!
        assertEquals("done", dose.status)
        assertEquals("2026-12-20", dose.vaccinatedOn)
        assertEquals("社区医院", dose.place)
        assertNull(dose.note)
        val m = g.mutations().single()
        assertEquals(DoseMutationType.MARK_DONE, m.type)
        assertEquals("pending", m.fromStatus)
        assertEquals("2026-12-20", m.vaccinatedOn)
        assertEquals(1000, m.now)
        assertEquals(9, m.actorUserId)
        assertTrue(g.events().single() is VaccinationDoseMarked)
        assertEquals(1000, g.events().single().occurredAt)
    }

    @Test
    fun markDoneFromSkippedClearsSkipReason() {
        val g = group(entry(10, 1, status = "skipped", skipReason = "发烧"))
        g.markDone(10, "2026-12-20", null, null, 9, today, 1000)
        assertNull(g.entryOf(10)!!.skipReason)
        assertEquals("skipped", g.mutations().single().fromStatus)
    }

    @Test
    fun markDoneFromDoneAllowedWithCasFromDone() {
        val g = group(entry(10, 1, status = "done", vaccinatedOn = "2026-12-01"))
        g.markDone(10, "2026-12-02", null, null, 9, today, 1000)
        assertEquals("done", g.mutations().single().fromStatus)
        assertEquals("2026-12-02", g.entryOf(10)!!.vaccinatedOn)
    }

    @Test
    fun markDoneValidatesDatesAndTexts() {
        val g = group(entry(10, 1))
        assertEquals("接种日期格式不对，应写成 2026-11-20 这样",
            failure { g.markDone(10, "2026/12/01", null, null, 9, today, 1) }.message)
        assertEquals("接种日期不能晚于今天",
            failure { g.markDone(10, "2026-12-26", null, null, 9, today, 1) }.message)
        assertEquals("接种日期不能早于宝宝的生日",
            failure { g.markDone(10, "2025-05-31", null, null, 9, today, 1) }.message)
        val longPlace = "地".repeat(41)
        val ex = failure { g.markDone(10, "2026-12-20", longPlace, null, 9, today, 1) }
        assertEquals(1053, ex.code)
        assertEquals("接种地点最多 40 个字", ex.message)
        assertEquals("备注最多 200 个字",
            failure { g.markDone(10, "2026-12-20", null, "备".repeat(201), 9, today, 1) }.message)
        assertTrue(g.mutations().isEmpty())
    }

    @Test
    fun markDoneRejectsUnknownItem() {
        val g = group(entry(10, 1))
        val ex = failure { g.markDone(99, "2026-12-20", null, null, 9, today, 1) }
        assertEquals(4011, ex.code)
        assertEquals(DomainErrorKind.NOT_FOUND, ex.kind)
    }

    // ------------------------------------------------------------------ undoDone / unskip

    @Test
    fun undoDoneBlockedWhenLaterDoseDone() {
        val g = group(entry(10, 1, status = "done", vaccinatedOn = "2026-12-01"),
            entry(11, 2, status = "done", vaccinatedOn = "2026-12-10"))
        val ex = failure { g.undoDone(10, 9, 1000) }
        assertEquals(1057, ex.code)
        assertEquals("请先撤销第 2 剂的接种记录", ex.message)
        assertEquals(VaccinationGapInfo(11, 2, "五联疫苗"), (ex.data as VaccinationOrderBlock).firstGap)
    }

    @Test
    fun undoDoneClearsRecordAndSkipsLaterSkipped() {
        val g = group(entry(10, 1, status = "done", vaccinatedOn = "2026-12-01"),
            entry(11, 2, status = "skipped"))
        g.undoDone(10, 9, 1000)
        val dose = g.entryOf(10)!!
        assertEquals("pending", dose.status)
        assertNull(dose.vaccinatedOn)
        assertEquals(DoseMutationType.UNDO_DONE, g.mutations().single().type)
    }

    @Test
    fun unskipBlockedWhenLaterDoseDone() {
        val g = group(entry(10, 1, status = "skipped"), entry(11, 2, status = "done"))
        val ex = failure { g.unskip(10, 9, 1000) }
        assertEquals(1057, ex.code)
        assertEquals("请先撤销第 2 剂的接种记录", ex.message)
    }

    @Test
    fun unskipAllowedReturnsToPending() {
        val g = group(entry(10, 1, status = "skipped", skipReason = "发烧"))
        g.unskip(10, 9, 1000)
        assertEquals("pending", g.entryOf(10)!!.status)
        assertNull(g.entryOf(10)!!.skipReason)
        assertEquals(DoseMutationType.UNSKIP, g.mutations().single().type)
    }

    // ------------------------------------------------------------------ skip

    @Test
    fun skipMatrix() {
        val done = group(entry(10, 1, status = "done"))
        val ex = failure { done.skip(10, null, 9, 1000) }
        assertEquals(1054, ex.code)
        assertEquals("已接种的剂次请先撤销接种记录，再标记为不接种", ex.message)

        val already = group(entry(10, 1, status = "skipped"))
        already.skip(10, "any", 9, 1000)
        assertTrue(already.mutations().isEmpty())
        assertTrue(already.events().isEmpty())

        val g = group(entry(10, 1))
        g.skip(10, "  过敏  ", 9, 1000)
        assertEquals("skipped", g.entryOf(10)!!.status)
        assertEquals("过敏", g.entryOf(10)!!.skipReason)
        assertEquals(DoseMutationType.MARK_SKIPPED, g.mutations().single().type)
        assertEquals("不接种原因最多 40 个字",
            failure { group(entry(20, 1)).skip(20, "因".repeat(41), 9, 1) }.message)
    }

    // ------------------------------------------------------------------ reschedule

    @Test
    fun rescheduleShiftsFollowingPendingOnly() {
        // 生日 2025-06-01；第 1 剂绝对日期 2026-12-01，第 2 剂绝对 2027-01-01，第 3 剂偏移 210 天
        val g = group(
            entry(10, 1, plannedOn = "2026-12-01"),
            entry(11, 2, plannedOn = "2027-01-01", doseAgeMonth = 8),
            entry(12, 3, status = "skipped", plannedOn = "2027-03-01", doseAgeMonth = 10),
            entry(13, 4, plannedOn = null, offsetDays = 10, doseAgeMonth = 12),
        )
        val out = g.reschedule(10, "2026-12-10", true, 9, today, 1000)
        assertEquals(9, out.diffDays)
        assertEquals(listOf(ShiftedDose(11, "2027-01-10"), ShiftedDose(13, "2026-06-20")), out.shifted)
        val types = g.mutations().map { it.type to it.itemId }
        assertEquals(listOf(
            DoseMutationType.UPDATE_PLAN to 10L,
            DoseMutationType.UPDATE_PLAN to 11L,
            DoseMutationType.SHIFT_OFFSET to 13L,
        ), types)
        assertEquals("2026-12-10", g.mutations()[0].plannedOn)
        assertEquals(0, g.mutations()[0].offsetDays)
        assertEquals(9, g.mutations()[2].deltaDays)
        // skipped 的 12 不动
        assertEquals("2027-03-01", g.entryOf(12)!!.plannedOn)
        // 偏移模式：只加偏移量（10 + 9），不碰 planned_on
        assertEquals("2026-06-20", g.entryOf(13)!!.plannedDay(birthday)!!.iso())
    }

    @Test
    fun rescheduleWithoutShiftLeavesFollowers() {
        val g = group(entry(10, 1, plannedOn = "2026-12-01"), entry(11, 2, plannedOn = "2027-01-01"))
        val out = g.reschedule(10, "2026-11-25", false, 9, today, 1000)
        assertEquals(-6, out.diffDays)
        assertTrue(out.shifted.isEmpty())
        assertEquals(1, g.mutations().size)
        assertEquals("2026-11-25", g.entryOf(10)!!.plannedOn)
    }

    @Test
    fun rescheduleSameDayWritesNothing() {
        val g = group(entry(10, 1, plannedOn = "2026-12-01"))
        val out = g.reschedule(10, "2026-12-01", true, 9, today, 1000)
        assertEquals(0, out.diffDays)
        assertTrue(g.mutations().isEmpty())
    }

    @Test
    fun rescheduleUnscheduledDoseSetsAbsoluteDateWithoutShift() {
        // plannedOn=null 且 doseAgeMonth=null → 计划日推不出（"未安排"）
        val g = group(entry(10, 1, plannedOn = null, doseAgeMonth = null),
            entry(11, 2, plannedOn = "2027-01-01", doseAgeMonth = 8))
        val out = g.reschedule(10, "2026-12-20", true, 9, today, 1000)
        assertEquals(0, out.diffDays)
        assertTrue(out.shifted.isEmpty())
        val m = g.mutations().single()
        assertEquals(DoseMutationType.UPDATE_PLAN, m.type)
        assertEquals("2026-12-20", m.plannedOn)
        assertEquals(0, m.offsetDays)
    }

    @Test
    fun rescheduleValidatesInput() {
        val g = group(entry(10, 1, plannedOn = "2026-12-01"))
        assertEquals(1047, failure { g.reschedule(10, " ", true, 9, today, 1) }.code)
        assertEquals("调整计划日期时，计划日期不能为空",
            failure { g.reschedule(10, null, true, 9, today, 1) }.message)
        assertEquals("计划日期格式不对，应写成 2026-11-20 这样",
            failure { g.reschedule(10, "2026-13-01", true, 9, today, 1) }.message)
        assertEquals("计划日期不能晚于一年以后",
            failure { g.reschedule(10, "2027-12-26", true, 9, today, 1) }.message)
        assertEquals("计划日期不能早于宝宝的生日",
            failure { g.reschedule(10, "2025-05-31", true, 9, today, 1) }.message)
        assertEquals(1054, failure { group(entry(30, 1, status = "done"))
            .reschedule(30, "2026-12-02", true, 9, today, 1) }.code)
    }

    // ------------------------------------------------------------------ remove

    @Test
    fun removeDoseGuards() {
        assertEquals(1054, failure { group(entry(10, 1, source = "auto"))
            .removeDose(10, 9, 1) }.code)
        assertEquals("这一剂已接种，请先撤销接种记录",
            failure { group(entry(10, 1, status = "done")).removeDose(10, 9, 1) }.message)
        assertEquals("后续剂次已接种，不能移除这一剂",
            failure { group(entry(10, 1), entry(11, 2, status = "done")).removeDose(10, 9, 1) }.message)
    }

    @Test
    fun removeDoseMarksOnlyThatDose() {
        val g = group(entry(10, 1), entry(11, 2))
        val out = g.removeDose(11, 9, 1000)
        assertEquals(RemovalOutcome(1, listOf(2), 0), out)
        assertEquals(listOf(10L), g.entries().map { it.itemId })
        assertEquals(DoseMutationType.SOFT_DELETE, g.mutations().single().type)
    }

    @Test
    fun removeGroupRefusesAnyDone() {
        val ex = failure { group(entry(10, 1, status = "skipped"),
            entry(11, 2, status = "done")).removeGroup(9, 1000) }
        assertEquals(1059, ex.code)
        assertEquals("这组里有已接种的剂次（第 2 剂），请先撤销接种记录", ex.message)
        val empty = failure { group().removeGroup(9, 1000) }
        assertEquals(4011, empty.code)
    }

    @Test
    fun removeGroupCountsRows() {
        val g = group(entry(10, 1, status = "pending"), entry(11, 2, status = "skipped"))
        val out = g.removeGroup(9, 1000)
        assertEquals(RemovalOutcome(2, listOf(1, 2), 1), out)
        val m = g.mutations().single()
        assertEquals(DoseMutationType.SOFT_DELETE_GROUP, m.type)
        assertEquals("grp_1", m.groupKey)
        assertTrue(g.entries().isEmpty())
    }

    // ------------------------------------------------------------------ 事件与重建

    @Test
    fun drainClearsEventsAndMutations() {
        val g = group(entry(10, 1))
        g.skip(10, null, 9, 1000)
        assertEquals(1, g.events().size)
        assertEquals(1, g.mutations().size)
        assertEquals(1, g.drainEvents().size)
        assertEquals(1, g.drainMutations().size)
        assertTrue(g.events().isEmpty())
        assertTrue(g.mutations().isEmpty())
    }

    @Test
    fun plannedDayDerivesFromBirthday() {
        // 2025-06-01 + 6 月 = 2025-12-01，再 + 5 天
        val dose = entry(10, 1, plannedOn = null, offsetDays = 5, doseAgeMonth = 6)
        assertEquals("2025-12-06", dose.plannedDay(birthday)!!.iso())
        assertNull(entry(10, 1, plannedOn = "bad").plannedDay(birthday))
        assertNull(entry(10, 1, plannedOn = null, doseAgeMonth = 6).plannedDay(null))
    }
}
