package io.github.lemnum.growth.common.business.diary

import io.github.lemnum.growth.common.domain.shared.DomainException
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class DiaryPeriodsTest {

    @Test
    fun validatesTimezoneOffsetRange() {
        DiaryPeriods.validateTzOffset(480)
        DiaryPeriods.validateTzOffset(1080)
        DiaryPeriods.validateTzOffset(-1080)
        assertFailsWith<IllegalArgumentException> { DiaryPeriods.validateTzOffset(1081) }
        assertFailsWith<IllegalArgumentException> { DiaryPeriods.validateTzOffset(-1081) }
    }

    @Test
    fun monthBoundsSplitAtLocalMidnight() {
        // 2026-11 在东八区：2026-10-31T16:00Z .. 2026-11-30T16:00Z
        assertContentEquals(
            longArrayOf(1_793_462_400_000L, 1_796_054_400_000L),
            DiaryPeriods.monthBounds("2026-11", 480),
        )
        // 2026-12 在东八区：2026-11-30T16:00Z .. 2026-12-31T16:00Z
        assertContentEquals(
            longArrayOf(1_796_054_400_000L, 1_798_732_800_000L),
            DiaryPeriods.monthBounds("2026-12", 480),
        )
        // 同一月份在 UTC 下就是自然月边界
        assertContentEquals(
            longArrayOf(1_796_083_200_000L, 1_798_761_600_000L),
            DiaryPeriods.monthBounds("2026-12", 0),
        )
    }

    @Test
    fun rejectsInvalidMonth() {
        for (bad in listOf(null, "", "2026-1", "2026-13", "2026-00", "26-12", "2026/12")) {
            val ex = assertFailsWith<DomainException> { DiaryPeriods.monthBounds(bad, 480) }
            assertEquals(1026, ex.code)
            assertEquals("月份格式不正确，应为 yyyy-MM", ex.message)
        }
    }

    @Test
    fun dayBoundsSplitAtLocalMidnight() {
        // 2026-12-14 在东八区
        assertContentEquals(
            longArrayOf(1_797_177_600_000L, 1_797_264_000_000L),
            DiaryPeriods.dayBounds("2026-12-14", 480),
        )
    }

    @Test
    fun rejectsInvalidDay() {
        for (bad in listOf(null, "", "2026-12-1", "2026-02-30", "2026-02-29", "2026-13-01")) {
            val ex = assertFailsWith<DomainException> { DiaryPeriods.dayBounds(bad, 480) }
            assertEquals(1026, ex.code)
            assertEquals("日期格式不正确，应为 yyyy-MM-dd", ex.message)
        }
    }

    @Test
    fun todayUsesLocalDateNotUtc() {
        // UTC 2026-11-30 16:30 = 北京时间 2026-12-01 00:30
        val instant = 1_796_056_200_000L
        val shanghai = DiaryPeriods.today(480, instant)
        assertEquals("12-01", shanghai.monthDay)
        assertEquals(1_796_054_400_000L, shanghai.todayStart)

        val utc = DiaryPeriods.today(0, instant)
        assertEquals("11-30", utc.monthDay)
        assertEquals(1_795_996_800_000L, utc.todayStart)
    }

    @Test
    fun monthDayOfUsesSameOffsetAlgorithm() {
        val instant = 1_796_056_200_000L
        assertEquals("12-01", DiaryPeriods.monthDayOf(instant, 480))
        assertEquals("11-30", DiaryPeriods.monthDayOf(instant, 0))
    }
}
