package io.github.lemnum.growth.common.foundation

import kotlin.test.Test
import kotlin.test.assertEquals

class CivilDateZoneTest {

    private val dec1Shanghai = 1_796_054_400_000L // 2026-12-01 00:00 +08:00

    @Test
    fun startOfDayMillisUsesOffset() {
        val day = CivilDate.epochDay(2026, 12, 1)
        assertEquals(dec1Shanghai, CivilDate.startOfDayMillis(day, 480))
        assertEquals(dec1Shanghai + 480 * 60_000L, CivilDate.startOfDayMillis(day, 0))
    }

    @Test
    fun localEpochDayCrossesMonthBoundaryAtLocalMidnight() {
        // UTC 2026-11-30 16:30 = 北京时间 2026-12-01 00:30
        val instant = 1_796_056_200_000L
        val dec1 = CivilDate.epochDay(2026, 12, 1)
        val nov30 = CivilDate.epochDay(2026, 11, 30)

        assertEquals(dec1, CivilDate.localEpochDay(instant, 480))
        assertEquals(nov30, CivilDate.localEpochDay(instant, 0))
        assertEquals(dec1, CivilDate.localEpochDay(dec1Shanghai, 480))
        assertEquals(nov30, CivilDate.localEpochDay(dec1Shanghai - 1, 480))
    }

    @Test
    fun negativeTimestampsFloorInsteadOfTruncating() {
        // -1ms 是 1969-12-31 23:59:59.999 UTC，仍属于 12-31，不能截断成 0（1970-01-01）
        assertEquals(-1L, CivilDate.localEpochDay(-1L, 0))
        assertEquals(0L, CivilDate.localEpochDay(0L, 0))
    }

    @Test
    fun formatsMonthDayAndIsoDay() {
        assertEquals("12-01", CivilDate.monthDayOf(CivilDate.epochDay(2026, 12, 1)))
        assertEquals("01-05", CivilDate.monthDayOf(CivilDate.epochDay(2026, 1, 5)))
        assertEquals("2026-12-01", CivilDate.isoDayOf(CivilDate.epochDay(2026, 12, 1)))
        assertEquals("1969-12-31", CivilDate.isoDayOf(-1L))
    }

    @Test
    fun endOfMonthRollsIntoNextMonth() {
        assertEquals(
            CivilDate.epochDay(2026, 12, 1),
            CivilDate.epochDay(2026, 11, 30) + 1,
        )
        assertEquals(
            CivilDate.epochDay(2025, 1, 1),
            CivilDate.epochDay(2024, 12, 31) + 1,
        )
    }
}
