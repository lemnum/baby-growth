package io.github.lemnum.growth.common.domain.growth

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class GrowthReferenceTest {

    @Test
    fun returnsTableOnlyForKnownMetricAndGender() {
        assertNotNull(GrowthReference.of("height", "male"))
        assertNotNull(GrowthReference.of("height", "female"))
        assertNotNull(GrowthReference.of("weight", "male"))
        assertNotNull(GrowthReference.of("weight", "female"))

        // 头围没有参考表；性别未知不给表；未知指标不给表
        assertNull(GrowthReference.of("head", "male"))
        assertNull(GrowthReference.of("weight", "unknown"))
        assertNull(GrowthReference.of("weight", null))
        assertNull(GrowthReference.of("height", "MALE"))
        assertNull(GrowthReference.of("bmi", "male"))
        assertNull(GrowthReference.of(null, "male"))
    }

    @Test
    fun sharedAgeAxisHas44Points() {
        val table = GrowthReference.of("weight", "male")!!
        val ages = table.ageMonths()
        assertEquals(44, ages.size)
        assertEquals(0, ages[0])
        assertEquals(24, ages[24])
        assertEquals(27, ages[25])
        assertEquals(81, ages[43])
        assertEquals(44, table.p3().size)
        assertEquals(44, table.p50().size)
        assertEquals(44, table.p97().size)
    }

    @Test
    fun valuesMatchPublishedStandard() {
        // 抽查几个对照原文的端点，防止搬运时错位
        val boysWeight = GrowthReference.of("weight", "male")!!
        assertEquals(2.8, boysWeight.p3()[0])
        assertEquals(3.5, boysWeight.p50()[0])
        assertEquals(4.2, boysWeight.p97()[0])
        assertEquals(18.2, boysWeight.p3()[43])
        assertEquals(23.4, boysWeight.p50()[43])
        assertEquals(30.6, boysWeight.p97()[43])

        val girlsHeight = GrowthReference.of("height", "female")!!
        assertEquals(46.8, girlsHeight.p3()[0])
        assertEquals(50.3, girlsHeight.p50()[0])
        assertEquals(53.8, girlsHeight.p97()[0])
        assertEquals(113.2, girlsHeight.p3()[43])
        assertEquals(122.1, girlsHeight.p50()[43])
        assertEquals(131.0, girlsHeight.p97()[43])
    }

    @Test
    fun sourceIsTheStandardName() {
        assertEquals("WS/T 423—2022《7岁以下儿童生长标准》附录 A", GrowthReference.SOURCE)
    }
}
