package io.github.lemnum.growth.common.domain.shared

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CivilDayTest {

    @Test
    fun parseAndFormatRoundTrip() {
        val day = CivilDay.parse("2026-12-25")!!
        assertEquals("2026-12-25", day.iso())
        assertEquals("12-25", day.monthDay())
        assertEquals("1970-01-01", CivilDay.of(0).iso())
        assertNull(CivilDay.parse("2026-02-30"))
        assertNull(CivilDay.parse("2026-1-1"))
        assertNull(CivilDay.parse(null))
    }

    @Test
    fun arithmeticDelegatesToCivilDate() {
        val day = CivilDay.parse("2024-01-31")!!
        assertEquals("2024-02-29", day.plusMonths(1).iso())
        assertEquals("2024-02-01", day.plusDays(1).iso())
        assertEquals("2025-01-31", day.plusYears(1).iso())
        assertEquals(29, day.daysUntil(CivilDay.parse("2024-02-29")!!))
        assertEquals(-1, day.plusDays(1).daysUntil(day))
    }

    @Test
    fun monthsUntilMatchesCompleteMonths() {
        assertEquals(0, CivilDay.parse("2024-01-31")!!.monthsUntil(CivilDay.parse("2024-02-29")!!))
        assertEquals(1, CivilDay.parse("2024-01-29")!!.monthsUntil(CivilDay.parse("2024-02-29")!!))
    }

    @Test
    fun compareAndEquality() {
        val a = CivilDay.parse("2026-01-01")!!
        val b = CivilDay.parse("2026-01-02")!!
        assertTrue(a.isBefore(b))
        assertFalse(a.isAfter(b))
        assertTrue(a < b)
        assertEquals(1, b.daysUntil(b) + 1)
    }

    @Test
    fun localDayBoundariesUseOffset() {
        // 东八区 12-01 00:30 = UTC 11-30 16:30：同一个瞬间在两个偏移下落在不同的日子
        val day = CivilDay.parse("2026-12-01")!!
        val millis = CivilDay.startOfDayMillis(day, 480) + 30 * 60_000L
        assertEquals("2026-12-01", CivilDay.ofLocalMillis(millis, 480).iso())
        assertEquals("2026-11-30", CivilDay.ofLocalMillis(millis, 0).iso())
        assertEquals(millis - 30 * 60_000L, CivilDay.startOfDayMillis(day, 480))
    }
}
