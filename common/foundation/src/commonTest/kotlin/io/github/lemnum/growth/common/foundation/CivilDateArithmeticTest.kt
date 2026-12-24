package io.github.lemnum.growth.common.foundation

import kotlin.test.Test
import kotlin.test.assertEquals

/** 日期加减与差值：逐例对齐 `java.time.LocalDate` / `ChronoUnit` 的口径。 */
class CivilDateArithmeticTest {

    private fun day(text: String): Long = CivilDate.parseDay(text)!!

    private fun iso(epochDay: Long): String = CivilDate.isoDayOf(epochDay)

    @Test
    fun plusDaysCrossesMonthAndYear() {
        assertEquals("2024-03-01", iso(CivilDate.plusDays(day("2024-02-29"), 1)))
        assertEquals("2023-12-31", iso(CivilDate.plusDays(day("2024-01-01"), -1)))
        assertEquals("2024-02-29", iso(CivilDate.plusDays(day("2024-02-28"), 1)))
    }

    @Test
    fun plusMonthsClampsToMonthEnd() {
        assertEquals("2024-02-29", iso(CivilDate.plusMonths(day("2024-01-31"), 1)))
        assertEquals("2023-02-28", iso(CivilDate.plusMonths(day("2023-01-31"), 1)))
        assertEquals("2024-04-30", iso(CivilDate.plusMonths(day("2024-03-31"), 1)))
        assertEquals("2024-02-29", iso(CivilDate.plusMonths(day("2024-01-29"), 1)))
        assertEquals("1969-11-30", iso(CivilDate.plusMonths(day("1969-12-31"), -1)))
    }

    @Test
    fun plusYearsHandlesLeapDay() {
        assertEquals("2025-02-28", iso(CivilDate.plusYears(day("2024-02-29"), 1)))
        assertEquals("2024-02-28", iso(CivilDate.plusYears(day("2023-02-28"), 1)))
        assertEquals("2021-06-01", iso(CivilDate.plusYears(day("2022-06-01"), -1)))
    }

    @Test
    fun monthsBetweenMatchesChronoUnit() {
        assertEquals(0, CivilDate.monthsBetween(day("2024-01-31"), day("2024-02-29")))
        assertEquals(1, CivilDate.monthsBetween(day("2024-01-31"), day("2024-03-01")))
        assertEquals(0, CivilDate.monthsBetween(day("2023-01-31"), day("2023-02-28")))
        assertEquals(11, CivilDate.monthsBetween(day("2024-02-29"), day("2025-02-28")))
        assertEquals(0, CivilDate.monthsBetween(day("2024-03-31"), day("2024-04-30")))
        assertEquals(0, CivilDate.monthsBetween(day("2024-01-30"), day("2024-02-29")))
        assertEquals(1, CivilDate.monthsBetween(day("2024-01-29"), day("2024-02-29")))
        assertEquals(13, CivilDate.monthsBetween(day("2025-06-01"), day("2026-07-01")))
        assertEquals(0, CivilDate.monthsBetween(day("2025-06-01"), day("2025-06-30")))
    }

    @Test
    fun daysBetweenIsSignedDayDifference() {
        assertEquals(29, CivilDate.daysBetween(day("2024-02-01"), day("2024-03-01")))
        assertEquals(-1, CivilDate.daysBetween(day("2024-03-01"), day("2024-02-29")))
        assertEquals(0, CivilDate.daysBetween(day("2024-02-29"), day("2024-02-29")))
    }
}
