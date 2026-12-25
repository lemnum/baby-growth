package io.github.lemnum.growth.common.domain.auth

import io.github.lemnum.growth.common.domain.shared.DomainException
import io.github.lemnum.growth.common.domain.shared.CivilDay
import io.github.lemnum.growth.common.domain.growth.GrowthRecord
import io.github.lemnum.growth.common.domain.growth.GrowthRules
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AuthPoliciesTest {

    @Test
    fun loginThrottlePolicyBounds() {
        assertFalse(LoginThrottlePolicy.isBlocked(4, 5))
        assertTrue(LoginThrottlePolicy.isBlocked(5, 5))
        assertTrue(LoginThrottlePolicy.isBlocked(6, 5))

        assertEquals(700L, LoginThrottlePolicy.windowThreshold(1_000L, 300L))
        // 最早一次失败在 now-1000，窗口 5 分钟：还需等 300000-1000 = 299000ms
        assertEquals(299_000L, LoginThrottlePolicy.waitMillis(1_000L, 2_000L, 300_000L))
        // 已过期：等待时间下界 0
        assertEquals(0L, LoginThrottlePolicy.waitMillis(0L, 500_000L, 300_000L))

        assertEquals(1L, LoginThrottlePolicy.waitMinutes(1L))
        assertEquals(1L, LoginThrottlePolicy.waitMinutes(60_000L))
        assertEquals(2L, LoginThrottlePolicy.waitMinutes(60_001L))
    }

    @Test
    fun smsCodePolicy() {
        assertEquals(6, SmsCodePolicy.CODE_LENGTH)
        assertEquals(5, SmsCodePolicy.MAX_VERIFY_FAIL)
        assertTrue(SmsCodePolicy.isCorrect("abc", "abc"))
        assertFalse(SmsCodePolicy.isCorrect("abc", "abd"))
        assertFalse(SmsCodePolicy.isCorrect(null, "abc"))
        assertFalse(SmsCodePolicy.isCorrect("abc", null))

        // verifyFailCount 是本次失败前的次数：第 5 次失败后置已用
        assertFalse(SmsCodePolicy.exhaustedAfterFailure(3))
        assertTrue(SmsCodePolicy.exhaustedAfterFailure(4))
        assertTrue(SmsCodePolicy.exhaustedAfterFailure(5))
    }

    @Test
    fun loginTicketExpiry() {
        assertFalse(LoginTicketPolicy.isExpired(1000L, 999L))
        assertFalse(LoginTicketPolicy.isExpired(1000L, 1000L))
        assertTrue(LoginTicketPolicy.isExpired(1000L, 1001L))
    }
}

class GrowthRecordTest {

    private val today = CivilDay.parse("2026-12-25")!!
    private val birthday = CivilDay.parse("2025-06-01")!!

    private fun failure(block: () -> Unit): DomainException =
        assertFailsWith<DomainException> { block() }

    @Test
    fun measureValidatesAtLeastOneValue() {
        val ex = failure { GrowthRecord.measure("2026-12-20", birthday, today, null, null, null) }
        assertEquals(1045, ex.code)
        assertEquals("身高、体重、头围至少填一项", ex.message)
    }

    @Test
    fun measureValidatesDate() {
        assertEquals("日期格式不对，应写成 2026-11-20 这样",
            failure { GrowthRecord.measure("2026-1-5", birthday, today, 80.0, null, null) }.message)
        assertEquals("日期格式不对，应写成 2026-11-20 这样",
            failure { GrowthRecord.measure(null, birthday, today, 80.0, null, null) }.message)
        assertEquals("测量日期不能晚于今天",
            failure { GrowthRecord.measure("2026-12-26", birthday, today, 80.0, null, null) }.message)
        assertEquals("测量日期不能早于宝宝的生日",
            failure { GrowthRecord.measure("2025-05-31", birthday, today, 80.0, null, null) }.message)
        // 生日缺失（历史数据）时跳过下限校验
        val ok = GrowthRecord.measure("2020-01-01", null, today, 80.0, null, null)
        assertEquals("2020-01-01", ok.measuredOn.iso())
        // 边界：今天、生日当天都合法
        GrowthRecord.measure("2026-12-25", birthday, today, 80.0, null, null)
        GrowthRecord.measure("2025-06-01", birthday, today, null, 5.2, null)
    }

    @Test
    fun measureConvertsUnitsAndKeepsUnmeasuredAsNull() {
        val record = GrowthRecord.measure(" 2026-12-20 ", birthday, today, 80.5, 10.25, null)
        assertEquals("2026-12-20", record.measuredOn.iso())
        assertEquals(805, record.heightMm)
        assertEquals(10250, record.weightG)
        assertNull(record.headMm)

        assertEquals(1046, failure {
            GrowthRecord.measure("2026-12-20", birthday, today, GrowthRules.HEIGHT_MAX_CM + 1, null, null)
        }.code)
    }
}
