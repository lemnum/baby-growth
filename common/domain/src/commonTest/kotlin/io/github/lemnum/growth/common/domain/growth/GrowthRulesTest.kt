package io.github.lemnum.growth.common.domain.growth

import io.github.lemnum.growth.common.domain.shared.DomainException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class GrowthRulesTest {

    @Test
    fun acceptsOnlySupportedMetrics() {
        assertEquals("height", GrowthRules.requireMetric("height"))
        assertEquals("weight", GrowthRules.requireMetric("weight"))
        assertEquals("head", GrowthRules.requireMetric("head"))
        for (bad in listOf(null, "", "foobar", "HEIGHT")) {
            val ex = assertFailsWith<DomainException> { GrowthRules.requireMetric(bad) }
            assertEquals(1045, ex.code)
            assertTrue(ex.message!!.contains("metric"))
        }
    }

    @Test
    fun rejectsAllNullInputs() {
        val ex = assertFailsWith<DomainException> { GrowthRules.requireAnyInput(null, null, null) }
        assertEquals(1045, ex.code)
        // 只填一项也合法
        GrowthRules.requireAnyInput(null, 9.5, null)
    }

    @Test
    fun heightRangeAndScaling() {
        assertNull(GrowthRules.heightMm(null))
        assertEquals(300, GrowthRules.heightMm(30.0))
        assertEquals(2500, GrowthRules.heightMm(250.0))
        // 249.99 该放过（范围只看输入值）
        assertEquals(2500, GrowthRules.heightMm(249.99))
        assertEquals(753, GrowthRules.heightMm(75.26))
        // 半值按 Math.round 语义向上
        assertEquals(756, GrowthRules.heightMm(75.55))

        val tooLow = assertFailsWith<DomainException> { GrowthRules.heightMm(29.99) }
        assertEquals(1046, tooLow.code)
        assertEquals("身高应在 30–250 cm 之间", tooLow.message)

        val tooHigh = assertFailsWith<DomainException> { GrowthRules.heightMm(250.01) }
        assertEquals(1046, tooHigh.code)
    }

    @Test
    fun weightRangeAndScaling() {
        assertNull(GrowthRules.weightG(null))
        assertEquals(500, GrowthRules.weightG(0.5))
        assertEquals(150000, GrowthRules.weightG(150.0))
        assertEquals(9870, GrowthRules.weightG(9.87))

        val ex = assertFailsWith<DomainException> { GrowthRules.weightG(0.49) }
        assertEquals(1046, ex.code)
        assertEquals("体重应在 0.5–150 kg 之间", ex.message)
    }

    @Test
    fun headRangeAndScaling() {
        assertNull(GrowthRules.headMm(null))
        assertEquals(200, GrowthRules.headMm(20.0))
        assertEquals(700, GrowthRules.headMm(70.0))
        assertFailsWith<DomainException> { GrowthRules.headMm(70.01) }
    }

    @Test
    fun nonFiniteValuesAreRejected() {
        assertFailsWith<DomainException> { GrowthRules.heightMm(Double.NaN) }
        assertFailsWith<DomainException> { GrowthRules.weightG(Double.POSITIVE_INFINITY) }
    }

    @Test
    fun unitAndValueMapping() {
        assertEquals("kg", GrowthRules.unitOf("weight"))
        assertEquals("cm", GrowthRules.unitOf("height"))
        assertEquals("cm", GrowthRules.unitOf("head"))

        assertEquals(75.3, GrowthRules.valueOf("height", 753, 9870, 456))
        assertEquals(9.87, GrowthRules.valueOf("weight", 753, 9870, 456))
        assertEquals(45.6, GrowthRules.valueOf("head", 753, 9870, 456))
        assertNull(GrowthRules.valueOf("height", null, 9870, 456))
        assertNull(GrowthRules.valueOf("unknown", 753, 9870, 456))
    }
}
