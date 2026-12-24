package io.github.lemnum.growth.common.domain.vaccination

import io.github.lemnum.growth.common.domain.shared.CivilDay
import io.github.lemnum.growth.common.domain.shared.DomainException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class VaccinePlanCalculatorTest {

    private val today = CivilDay.parse("2026-12-25")!!

    @Test
    fun planDatesRespectsAgeMonthAndMinimumInterval() {
        val birthday = CivilDay.parse("2026-11-01")!!
        val doses = listOf(PlanDose(0, null), PlanDose(1, 30), PlanDose(2, 30))
        val dates = VaccinePlanCalculator.planDates(doses, 1, 3, birthday, today, null)
        // 第 1 剂：生日 + 0 月 = 2026-11-01，早于今天 → 取今天
        // 第 2 剂：max(2026-12-01, 2026-12-25 + 30d = 2027-01-24)
        // 第 3 剂：max(2027-01-01, 2027-01-24 + 30d = 2027-02-23)
        assertEquals(listOf("2026-12-25", "2027-01-24", "2027-02-23"), dates.map { it.iso() })
    }

    @Test
    fun planDatesUsesExplicitFirstDate() {
        val birthday = CivilDay.parse("2026-11-01")!!
        val doses = listOf(PlanDose(0, null), PlanDose(1, 30))
        val explicit = CivilDay.parse("2026-12-10")!!
        val dates = VaccinePlanCalculator.planDates(doses, 1, 2, birthday, today, explicit)
        assertEquals(listOf("2026-12-10", "2027-01-09"), dates.map { it.iso() })
    }

    @Test
    fun planDatesMissingIntervalMeansZero() {
        val birthday = CivilDay.parse("2026-12-01")!!
        val doses = listOf(PlanDose(2, null), PlanDose(2, null))
        val dates = VaccinePlanCalculator.planDates(doses, 1, 2, birthday, today, null)
        // 两剂都按 2 月龄：2027-02-01；第二剂间隔为空按 0 → 仍为 2027-02-01
        assertEquals(listOf("2027-02-01", "2027-02-01"), dates.map { it.iso() })
    }

    @Test
    fun planDatesWithoutBirthdayFallsBackToToday() {
        val doses = listOf(PlanDose(6, 28))
        val dates = VaccinePlanCalculator.planDates(doses, 1, 1, null, today, null)
        assertEquals(listOf("2026-12-25"), dates.map { it.iso() })
    }

    @Test
    fun planDatesSupportsStartOffset() {
        val birthday = CivilDay.parse("2026-01-01")!!
        val doses = listOf(PlanDose(6, null), PlanDose(8, 28), PlanDose(12, 30))
        val dates = VaccinePlanCalculator.planDates(doses, 2, 2, birthday, today, null)
        // 第 1 剂为主：max(2026-09-01, 今天) = 今天
        // 第 3 剂：max(2027-01-01, 今天 + 30) = 2027-01-24
        assertEquals(listOf("2026-12-25", "2027-01-24"), dates.map { it.iso() })
    }

    @Test
    fun doseRangeLabelFormatsSingleAndRange() {
        assertEquals("第1/3剂", VaccinePlanCalculator.doseRangeLabel(1, 1, 3))
        assertEquals("第2–4剂", VaccinePlanCalculator.doseRangeLabel(2, 3, 4))
        assertEquals("第3–4剂", VaccinePlanCalculator.doseRangeLabel(3, 2, 5))
    }

    @Test
    fun stageLabels() {
        assertEquals("其他", VaccinePlanCalculator.stageLabel(null))
        assertEquals("出生", VaccinePlanCalculator.stageLabel(0))
        assertEquals("6月龄", VaccinePlanCalculator.stageLabel(6))
        assertEquals("23月龄", VaccinePlanCalculator.stageLabel(23))
        assertEquals("2周岁", VaccinePlanCalculator.stageLabel(24))
        assertEquals("2岁6月", VaccinePlanCalculator.stageLabel(30))
    }

    @Test
    fun requirePlanDayValidatesRange() {
        val birthday = CivilDay.parse("2025-06-01")!!
        assertEquals("2026-12-30",
            VaccinePlanCalculator.requirePlanDay("2026-12-30", birthday, today).iso())
        assertEquals("2027-12-25",
            VaccinePlanCalculator.requirePlanDay("2027-12-25", birthday, today).iso())
        assertFail(1047, "计划日期不能晚于一年以后") {
            VaccinePlanCalculator.requirePlanDay("2027-12-26", birthday, today)
        }
        assertFail(1047, "计划日期不能早于宝宝的生日") {
            VaccinePlanCalculator.requirePlanDay("2025-05-31", birthday, today)
        }
        assertFail(1047, "计划日期格式不对，应写成 2026-11-20 这样") {
            VaccinePlanCalculator.requirePlanDay("2026-2-1", birthday, today)
        }
    }

    @Test
    fun requireVaccinatedDayRejectsFutureAndBeforeBirthday() {
        val birthday = CivilDay.parse("2025-06-01")!!
        assertEquals("2026-12-25",
            VaccinePlanCalculator.requireVaccinatedDay("2026-12-25", birthday, today).iso())
        assertFail(1047, "接种日期不能晚于今天") {
            VaccinePlanCalculator.requireVaccinatedDay("2026-12-26", birthday, today)
        }
        assertFail(1047, "接种日期不能早于宝宝的生日") {
            VaccinePlanCalculator.requireVaccinatedDay("2025-05-31", birthday, today)
        }
        assertFail(1047, "接种日期格式不对，应写成 2026-11-20 这样") {
            VaccinePlanCalculator.requireVaccinatedDay("", birthday, today)
        }
    }

    @Test
    fun requireTextTrimsAndBounds() {
        assertNull(VaccinePlanCalculator.requireText(null, 10, "备注"))
        assertNull(VaccinePlanCalculator.requireText("   ", 10, "备注"))
        assertEquals("社区医院", VaccinePlanCalculator.requireText(" 社区医院 ", 10, "备注"))
        val ex = assertFailsWith<DomainException> {
            VaccinePlanCalculator.requireText("字".repeat(41), 40, "接种地点")
        }
        assertEquals(1053, ex.code)
        assertEquals("接种地点最多 40 个字", ex.message)
    }

    private fun assertFail(code: Int, message: String, block: () -> Unit) {
        val ex = assertFailsWith<DomainException> { block() }
        assertEquals(code, ex.code)
        assertEquals(message, ex.message)
    }
}
