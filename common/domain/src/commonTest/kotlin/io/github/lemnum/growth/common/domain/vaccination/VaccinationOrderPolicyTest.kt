package io.github.lemnum.growth.common.domain.vaccination

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class VaccinationOrderPolicyTest {

    private fun dose(no: Int, status: String) = VaccinationDose(no, status)

    @Test
    fun reportsTheSmallestUnhandledPrefixDose() {
        val doses = listOf(dose(1, "done"), dose(2, "pending"), dose(3, "pending"), dose(4, "done"))
        // 只报第一个缺口：一次列三个缺口对用户是噪音
        assertEquals(2, VaccinationOrderPolicy.firstGap(doses, 4)?.doseNo)
        assertNull(VaccinationOrderPolicy.firstGap(doses, 1))
        assertNull(VaccinationOrderPolicy.firstGap(doses, 2))
    }

    @Test
    fun skippedCountsAsHandled() {
        val doses = listOf(dose(1, "skipped"), dose(2, "pending"))
        assertNull(VaccinationOrderPolicy.firstGap(doses, 2))
        assertTrue(VaccinationOrderPolicy.prefixClear(doses, 2))
    }

    @Test
    fun alreadyDonePrefixIsClear() {
        val doses = listOf(dose(1, "done"), dose(2, "skipped"), dose(3, "done"))
        assertNull(VaccinationOrderPolicy.firstGap(doses, 3))
        assertTrue(VaccinationOrderPolicy.prefixClear(doses, 3))
        // 第 2 剂不是 done 但已处理过，所以后面标记第 3 剂不拦
        assertFalse(doses.filter { it.doseNo < 2 }.any { !VaccinationOrderPolicy.handled(it.status) })
    }

    @Test
    fun undoBlockedBySmallestDoneAfter() {
        val doses = listOf(dose(1, "done"), dose(2, "skipped"), dose(3, "done"), dose(4, "done"))
        // 报最小的那条 done：从后往前撤是用户唯一能走通的路
        assertEquals(3, VaccinationOrderPolicy.doneAfter(doses, 1)?.doseNo)
        assertEquals(4, VaccinationOrderPolicy.doneAfter(doses, 3)?.doseNo)
        assertNull(VaccinationOrderPolicy.doneAfter(doses, 4))
        assertFalse(VaccinationOrderPolicy.nothingDoneAfter(doses, 1))
        assertTrue(VaccinationOrderPolicy.nothingDoneAfter(doses, 4))
    }

    @Test
    fun statusMustMatchExactly() {
        // 状态是数据库枚举文本，大小写/空白不对不算 done
        val doses = listOf(dose(1, "DONE"), dose(2, "Done"), dose(3, "done"))
        assertEquals(3, VaccinationOrderPolicy.doneAfter(doses, 0)?.doseNo)
    }
}
