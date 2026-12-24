package io.github.lemnum.growth.common.business.growth

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class GrowthAgeRulesTest {

    @Test
    fun twelveMonthsIsNotTwelvePointTwo() {
        // 365 天 / 30.4375 = 11.99 → 保留一位 12.0；若用 30 天会把 12 个月的孩子算成 12.2
        assertEquals(12.0, GrowthAgeRules.ageMonths("2025-01-01", "2026-01-01"))
    }

    @Test
    fun roundsToOneDecimal() {
        assertEquals(1.0, GrowthAgeRules.ageMonths("2026-01-01", "2026-01-31"))
        assertEquals(5.9, GrowthAgeRules.ageMonths("2025-01-01", "2025-07-01"))
        assertEquals(0.0, GrowthAgeRules.ageMonths("2026-01-01", "2026-01-01"))
    }

    @Test
    fun handlesLeapDay() {
        assertEquals(0.0, GrowthAgeRules.ageMonths("2024-02-29", "2024-03-01"))
        // 2024-02-29 → 2025-02-28 是 365 天（跨过一个闰日后的平年）
        assertEquals(12.0, GrowthAgeRules.ageMonths("2024-02-29", "2025-02-28"))
    }

    @Test
    fun invalidDatesReturnNullInsteadOfThrowing() {
        assertNull(GrowthAgeRules.ageMonths(null, "2026-01-01"))
        assertNull(GrowthAgeRules.ageMonths("2025-01-01", null))
        assertNull(GrowthAgeRules.ageMonths("2025-02-30", "2026-01-01"))
        assertNull(GrowthAgeRules.ageMonths("2025/01/01", "2026-01-01"))
    }
}
