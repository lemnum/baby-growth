package io.github.lemnum.growth.common.foundation

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CivilDateTest {

    @Test
    fun epochDayZeroIsUnixEpoch() {
        assertEquals(0L, CivilDate.epochDay(1970, 1, 1))
        assertEquals(1L, CivilDate.epochDay(1970, 1, 2))
        assertEquals(-1L, CivilDate.epochDay(1969, 12, 31))
    }

    @Test
    fun roundTripsThroughYearMonthDay() {
        val cases = listOf(
            Triple(1970, 1, 1),
            Triple(1969, 12, 31),
            Triple(2024, 2, 29),
            Triple(2026, 12, 14),
            Triple(2000, 2, 29),
            Triple(1900, 3, 1),
        )
        for ((y, m, d) in cases) {
            val day = CivilDate.epochDay(y, m, d)
            assertEquals(y, CivilDate.yearOf(day))
            assertEquals(m, CivilDate.monthOf(day))
            assertEquals(d, CivilDate.dayOf(day))
        }
    }

    @Test
    fun leapYearRules() {
        assertTrue(CivilDate.isLeapYear(2024))
        assertTrue(CivilDate.isLeapYear(2000))
        assertFalse(CivilDate.isLeapYear(1900))
        assertFalse(CivilDate.isLeapYear(2025))
        assertEquals(29, CivilDate.daysInMonth(2024, 2))
        assertEquals(28, CivilDate.daysInMonth(2025, 2))
        assertEquals(0, CivilDate.daysInMonth(2026, 13))
    }

    @Test
    fun parseDayRejectsInvalidDates() {
        assertNull(CivilDate.parseDay(null))
        assertNull(CivilDate.parseDay("2026-2-3"))
        assertNull(CivilDate.parseDay("2026-02-30"))
        assertNull(CivilDate.parseDay("2026-02-29"))
        assertNull(CivilDate.parseDay("2026-13-01"))
        assertNotNull(CivilDate.parseDay("2024-02-29"))
    }

    @Test
    fun parseMonthReturnsYearAndMonth() {
        assertEquals(listOf(2026, 12), CivilDate.parseMonth("2026-12")?.toList())
        assertNull(CivilDate.parseMonth("2026-13"))
        assertNull(CivilDate.parseMonth("2026-1"))
        assertNull(CivilDate.parseMonth(null))
    }
}
