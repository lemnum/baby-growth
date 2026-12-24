package io.github.lemnum.growth.common.domain.family

import io.github.lemnum.growth.common.domain.shared.DomainException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class RemarkRulesTest {

    @Test
    fun normalizesBlankToNull() {
        assertNull(RemarkRules.normalize(null))
        assertNull(RemarkRules.normalize(""))
        assertNull(RemarkRules.normalize("   "))
        assertEquals("外婆", RemarkRules.normalize("  外婆  "))
    }

    @Test
    fun twentyCharactersPassAndTwentyOneRejected() {
        val twenty = "一".repeat(20)
        assertEquals(twenty, RemarkRules.normalizeAndValidate("  $twenty  "))

        val ex = assertFailsWith<DomainException> { RemarkRules.normalizeAndValidate("一".repeat(21)) }
        assertEquals(1020, ex.code)
        assertEquals("备注最多 20 个字", ex.message)
        // 不静默截断：21 个字符就是拒绝，不是返回前 20 个
    }

    @Test
    fun blankInputBecomesNullWithoutError() {
        assertNull(RemarkRules.normalizeAndValidate("   "))
        assertNull(RemarkRules.normalizeAndValidate(null))
    }
}
