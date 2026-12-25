package io.github.lemnum.growth.common.business.notification

import io.github.lemnum.growth.common.domain.shared.CivilDay
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NotificationWindowsTest {

    @Test
    fun plannedDayPrefersExplicitDate() {
        val planned = ReminderWindow.plannedDay("2026-12-26", "2025-06-01", 18, 0)
        assertEquals("2026-12-26", planned!!.iso())
    }

    @Test
    fun plannedDayDerivesFromBirthdayAndOffset() {
        // 2025-06-01 + 18 月 = 2026-12-01，再 + offset 25 天 = 2026-12-26
        val planned = ReminderWindow.plannedDay(null, "2025-06-01", 18, 25)
        assertEquals("2026-12-26", planned!!.iso())
        // plannedOn 为空白等同未定
        val blank = ReminderWindow.plannedDay("  ", "2025-06-01", 6, 0)
        assertEquals("2025-12-01", blank!!.iso())
    }

    @Test
    fun plannedDayReturnsNullWhenIncompleteOrInvalid() {
        assertNull(ReminderWindow.plannedDay(null, "2025-06-01", null, 5))
        assertNull(ReminderWindow.plannedDay(null, null, 6, 0))
        assertNull(ReminderWindow.plannedDay(null, "2025-02-30", 6, 0))
        assertNull(ReminderWindow.plannedDay("2026-13-01", "2025-06-01", 6, 0))
    }

    @Test
    fun dueAndTargetDay() {
        val today = CivilDay.parse("2026-12-25")!!
        val target = ReminderWindow.targetDay(today)
        assertEquals("2026-12-26", target.iso())
        assertTrue(ReminderWindow.isDueOn(CivilDay.parse("2026-12-26"), target))
        assertFalse(ReminderWindow.isDueOn(CivilDay.parse("2026-12-27"), target))
        assertFalse(ReminderWindow.isDueOn(null, target))
    }

    @Test
    fun digestWindowUsesLocalDayBoundary() {
        // UTC 2026-12-24 16:30 在东八区是 2026-12-25 00:30 → 本地日从 2026-12-24 16:00 UTC 起
        val now = 1_798_129_800_000L
        val dayStart = DigestWindow.dayStartMillis(now, 480)
        assertEquals("2026-12-25", CivilDay.ofLocalMillis(now, 480).iso())
        assertEquals("2026-12-25", CivilDay.ofLocalMillis(dayStart, 480).iso())
        // 零点前 1 毫秒仍属于前一天
        assertEquals("2026-12-24", CivilDay.ofLocalMillis(dayStart - 1, 480).iso())
        assertTrue(dayStart <= now && now - dayStart < 24 * 3600_000L)
    }

    @Test
    fun effectiveSinceResetsAcrossDaysAndKeepsSameDayWatermark() {
        val dayStart = 1_000_000L
        assertEquals(dayStart, DigestWindow.effectiveSince(null, dayStart))
        // 昨天的水位早于今天零点：回到零点
        assertEquals(dayStart, DigestWindow.effectiveSince(dayStart - 500L, dayStart))
        // 当天内已跑过：沿用较新的水位
        assertEquals(dayStart + 800L, DigestWindow.effectiveSince(dayStart + 800L, dayStart))
    }

    @Test
    fun dedupeKeyIsPerUserPerDay() {
        assertEquals("interaction_digest:7:1000", DigestWindow.dedupeKey(7L, 1000L))
    }
}
