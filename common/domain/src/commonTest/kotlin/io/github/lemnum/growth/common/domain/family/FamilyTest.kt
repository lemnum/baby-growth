package io.github.lemnum.growth.common.domain.family

import io.github.lemnum.growth.common.domain.shared.DomainErrorKind
import io.github.lemnum.growth.common.domain.shared.DomainException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class FamilyTest {

    private val now = 1_760_000_000_000L
    private val dayStart = 1_759_996_800_000L
    private val day = 24 * 3600_000L

    private val ownerActor = MemberActor(1L, 10L, "parent", true, true)
    private val parentActor = MemberActor(2L, 11L, "parent", false, true)
    private val kidActor = MemberActor(3L, 12L, "kid", false, true)

    private fun family(status: String = "active", freezeAt: Long? = null,
                       purgeAt: Long? = null): Family = Family.reconstruct(
        100L, "小明家", 1L, status, freezeAt, purgeAt,
        listOf(
            FamilyMember(1L, 10L, "parent", true, null, 1000L),
            FamilyMember(2L, 11L, "parent", false, "二姨", 2000L),
            FamilyMember(3L, 12L, "kid", false, null, 3000L),
        ),
    )

    private fun failure(block: () -> Unit): DomainException =
        assertFailsWith<DomainException> { block() }

    // ------------------------------------------------------------------ 资料

    @Test
    fun updateProfileRequiresOwner() {
        val ex = failure { family().updateProfile(parentActor, "新名字", null, true, now, dayStart) }
        assertEquals(3007, ex.code)
        assertEquals(DomainErrorKind.FORBIDDEN, ex.kind)
    }

    @Test
    fun updateProfileValidatesNameAndCover() {
        assertEquals(1005, failure { family().updateProfile(ownerActor, "   ", null, true, now, dayStart) }.code)
        assertEquals(1005, failure { family().updateProfile(ownerActor, "a".repeat(21), null, true, now, dayStart) }.code)
        val cover = failure { family().updateProfile(ownerActor, "小明家", 9L, false, now, dayStart) }
        assertEquals(1028, cover.code)
        assertEquals(DomainErrorKind.VALIDATION, cover.kind)
    }

    @Test
    fun updateProfileOnlyConsumesRenameQuotaWhenNameReallyChanges() {
        // 改名：dayStart 生效
        val renamed = family()
        assertTrue(renamed.updateProfile(ownerActor, " 小红家 ", null, true, now, dayStart))
        val m1 = renamed.drainMutations().single() as UpdateFamilyProfile
        assertEquals("小红家", m1.name)
        assertEquals(dayStart, m1.dayStart)
        assertEquals("小红家", renamed.name())

        // 只换封面：名字没变，dayStart 传 0 跳过改名冷却
        val coverOnly = family()
        assertFalse(coverOnly.updateProfile(ownerActor, "小明家", 5L, true, now, dayStart))
        val m2 = coverOnly.drainMutations().single() as UpdateFamilyProfile
        assertEquals(5L, m2.coverFileId)
        assertEquals(0L, m2.dayStart)
    }

    // ------------------------------------------------------------------ 转让

    @Test
    fun transferOwnershipRules() {
        val fam = family()
        assertEquals(3007, failure { fam.transferOwnership(parentActor, 1L, now) }.code)
        assertEquals(1023, failure { fam.transferOwnership(ownerActor, 1L, now) }.code)
        assertEquals(4008, failure { fam.transferOwnership(ownerActor, 99L, now) }.code)
        assertEquals(3011, failure { fam.transferOwnership(ownerActor, 3L, now) }.code)
        assertEquals(DomainErrorKind.FORBIDDEN,
            failure { fam.transferOwnership(ownerActor, 3L, now) }.kind)
    }

    @Test
    fun transferOwnershipSwapsOwnerAndRecordsMutation() {
        val fam = family()
        fam.transferOwnership(ownerActor, 2L, now)
        assertEquals(2L, fam.ownerMemberId())
        assertTrue(fam.members().first { it.memberId == 2L }.isOwner)
        assertFalse(fam.members().first { it.memberId == 1L }.isOwner)
        val m = fam.drainMutations().single() as TransferFamilyOwner
        assertEquals(1L, m.fromMemberId)
        assertEquals(2L, m.toMemberId)
    }

    // ------------------------------------------------------------------ 生命周期

    @Test
    fun requestDeleteRequiresOwnerAndMatchingName() {
        val fam = family()
        assertEquals(3007, failure { fam.requestDelete(parentActor, "小明家", false, 7, now) }.code)
        val wrong = failure { fam.requestDelete(ownerActor, " 小红家 ", false, 7, now) }
        assertEquals(1022, wrong.code)
        assertTrue(wrong.message!!.contains("「小明家」"))
        assertTrue(fam.drainMutations().isEmpty())
    }

    @Test
    fun requestDeletePreparesDelayAndRevokesInvites() {
        val fam = family()
        val result = fam.requestDelete(ownerActor, " 小明家 ", false, 7, now)
        assertEquals(now + 7 * day, result.purgeAvailableAt)
        assertFalse(result.emptyFamily)
        assertEquals("frozen", fam.status())
        assertEquals(now, fam.freezeAt())
        assertEquals(now + 7 * day, fam.purgeAvailableAt())
        val mutations = fam.drainMutations()
        val freeze = mutations[0] as FreezeFamily
        assertEquals(now, freeze.now)
        assertEquals(now + 7 * day, freeze.availableAt)
        assertEquals(10L, freeze.by)
        assertTrue(mutations[1] is RevokeFamilyInvites)
    }

    @Test
    fun requestDeleteClampsDelayAndSkipsForEmptyFamily() {
        val clampedLow = family().requestDelete(ownerActor, "小明家", false, 2, now)
        assertEquals(now + 7 * day, clampedLow.purgeAvailableAt)
        val clampedHigh = family().requestDelete(ownerActor, "小明家", false, 99, now)
        assertEquals(now + 30 * day, clampedHigh.purgeAvailableAt)
        val empty = family().requestDelete(ownerActor, "小明家", true, 7, now)
        assertEquals(now, empty.purgeAvailableAt)
        assertTrue(empty.emptyFamily)
    }

    @Test
    fun requestDeleteRejectsRepeatOrNonActive() {
        val frozen = family("frozen", now, now + day)
        val repeat = failure { frozen.requestDelete(ownerActor, "小明家", false, 7, now) }
        assertEquals(5009, repeat.code)
        assertEquals("该家庭已申请删除，请勿重复操作", repeat.message)
        val purging = family("purging")
        val changed = failure { purging.requestDelete(ownerActor, "小明家", false, 7, now) }
        assertEquals(5009, changed.code)
        assertEquals("家庭状态已变更，请刷新后重试", changed.message)
    }

    @Test
    fun cancelDeleteOnlyFromFrozen() {
        val active = family()
        val ex = failure { active.cancelDelete(ownerActor, now) }
        assertEquals(5009, ex.code)
        assertEquals("该家庭当前不在冷静期，无需撤销", ex.message)
        assertEquals(3007, failure { family("frozen", now, now + day).cancelDelete(parentActor, now) }.code)

        val frozen = family("frozen", now, now + day)
        frozen.cancelDelete(ownerActor, now + 1)
        assertEquals("active", frozen.status())
        assertEquals(null, frozen.freezeAt())
        assertEquals(null, frozen.purgeAvailableAt())
        assertEquals(now + 1, (frozen.drainMutations().single() as UnfreezeFamily).now)
    }

    @Test
    fun confirmDeleteChecksDueTimeBeforeClaiming() {
        val notDue = family("frozen", now, now + 10_000)
        val ex = failure { notDue.confirmDelete(ownerActor, now) }
        assertEquals(3013, ex.code)
        assertEquals(DomainErrorKind.FORBIDDEN, ex.kind)
        assertEquals("冷静期还剩 10 秒，暂时无法删除", ex.message)

        val active = family()
        assertEquals(5009, failure { active.confirmDelete(ownerActor, now) }.code)
        assertEquals(3007, failure { family("frozen").confirmDelete(parentActor, now) }.code)
    }

    @Test
    fun confirmDeleteTransitionsToPurgingAndEjectsMembers() {
        val due = family("frozen", now - day, now - 1)
        assertTrue(due.confirmDelete(ownerActor, now))
        assertEquals("purging", due.status())
        assertTrue(due.members().isEmpty())
        val mutations = due.drainMutations()
        assertTrue(mutations[0] is ClaimFamilyForPurge)
        assertTrue(mutations[1] is EjectFamilyMembers)
        assertTrue(mutations[2] is ZeroFamilyMembers)
        assertTrue(mutations[3] is RevokeFamilyInvites)

        // 已在 purging：幂等返回 false，且不再产生写指令
        assertFalse(due.confirmDelete(ownerActor, now + 1))
        assertTrue(due.drainMutations().isEmpty())
    }

    // ------------------------------------------------------------------ 成员

    @Test
    fun removeMemberRules() {
        val fam = family()
        assertEquals(3007, failure { fam.removeMember(parentActor, 3L, now) }.code)
        assertEquals(4008, failure { fam.removeMember(ownerActor, 99L, now) }.code)
        assertEquals(3010, failure { fam.removeMember(ownerActor, 1L, now) }.code)

        val target = fam.removeMember(ownerActor, 2L, now)
        assertEquals(11L, target.userId)
        val m = fam.drainMutations().single() as MarkFamilyMemberLeft
        assertEquals(2L, m.memberId)
        assertEquals("removed", m.status)
        assertEquals("kicked", m.exitReason)
        assertEquals("该成员已不在这个家庭里", m.conflictMessage)
        assertFalse(fam.members().any { it.memberId == 2L })
    }

    @Test
    fun leaveRejectsOwnerAndRecordsLeft() {
        assertEquals(3010, failure { family().leave(ownerActor, now) }.code)
        val fam = family()
        fam.leave(kidActor, now)
        val m = fam.drainMutations().single() as MarkFamilyMemberLeft
        assertEquals(3L, m.memberId)
        assertEquals("left", m.status)
        assertEquals("left", m.exitReason)
        assertEquals("你已经不在这个家庭里了", m.conflictMessage)
        assertFalse(fam.members().any { it.memberId == 3L })
    }

    @Test
    fun changeMemberRoleValidatesTargetAndOwner() {
        val fam = family()
        val roles = listOf("parent", "relative", "kid")
        assertEquals(3007, failure { fam.changeMemberRole(parentActor, 3L, "kid", roles, now) }.code)
        assertEquals(1020, failure { fam.changeMemberRole(ownerActor, 2L, null, roles, now) }.code)
        assertEquals("请选择角色", failure { fam.changeMemberRole(ownerActor, 2L, " ", roles, now) }.message)
        assertEquals("角色不存在：guest",
            failure { fam.changeMemberRole(ownerActor, 2L, "guest", roles, now) }.message)
        assertEquals(4008, failure { fam.changeMemberRole(ownerActor, 99L, "kid", roles, now) }.code)
        assertEquals(3011, failure { fam.changeMemberRole(ownerActor, 1L, "kid", roles, now) }.code)

        fam.changeMemberRole(ownerActor, 3L, "relative", roles, now)
        assertEquals("relative", fam.members().first { it.memberId == 3L }.role)
        val m = fam.drainMutations().single() as ChangeFamilyMemberRole
        assertEquals("relative", m.roleCode)
    }

    @Test
    fun setMemberRemarkNormalizesAndRejectsSelf() {
        val fam = family()
        assertEquals(3007, failure { fam.setMemberRemark(parentActor, 3L, "宝宝", now) }.code)
        assertEquals("不能给自己写备注", failure { fam.setMemberRemark(ownerActor, 1L, "我", now) }.message)
        assertEquals(1020, failure { fam.setMemberRemark(ownerActor, 2L, "a".repeat(21), now) }.code)

        fam.setMemberRemark(ownerActor, 2L, "  二姨  ", now)
        val m = fam.drainMutations().single() as ChangeFamilyMemberRemark
        assertEquals("二姨", m.remark)
        fam.setMemberRemark(ownerActor, 2L, "   ", now)
        assertEquals(null, (fam.drainMutations().single() as ChangeFamilyMemberRemark).remark)
    }

    @Test
    fun operationsRecordDomainEventsAndDrainClears() {
        val fam = family()
        fam.updateProfile(ownerActor, "新家", null, true, now, dayStart)
        assertNotNull(fam.drainEvents().single() as? FamilyProfileChanged)
        assertTrue(fam.drainEvents().isEmpty())
    }
}
