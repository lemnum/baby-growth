package io.github.lemnum.growth.common.domain.family

import io.github.lemnum.growth.common.domain.shared.CivilDay
import io.github.lemnum.growth.common.domain.shared.DomainException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class FamilyRulesTest {

    private fun failure(block: () -> Unit): DomainException =
        assertFailsWith<DomainException> { block() }

    // ------------------------------------------------------------------ 权限

    @Test
    fun switchAllowsOwnerShortCircuits() {
        assertTrue(FamilyPermissionRules.switchAllows(true, false, false))
        assertTrue(FamilyPermissionRules.switchAllows(true, null, null))
    }

    @Test
    fun switchAllowsPrefersCellThenTemplateThenDeny() {
        assertTrue(FamilyPermissionRules.switchAllows(false, true, false))
        assertFalse(FamilyPermissionRules.switchAllows(false, false, true))
        assertTrue(FamilyPermissionRules.switchAllows(false, null, true))
        assertFalse(FamilyPermissionRules.switchAllows(false, null, false))
        assertFalse(FamilyPermissionRules.switchAllows(false, null, null))
    }

    @Test
    fun capabilitiesResolvesEachPermWithTemplateFallback() {
        val template = mapOf("kid|diary.post" to true, "kid|diary.like" to false)
        val cells = mapOf("kid|diary.post" to false)
        val resolved = FamilyPermissionRules.capabilities(false, "kid", cells, template)
        // 本家庭格子优先于模板
        assertFalse(resolved.allows["diary.post"]!!)
        // 缺格则读模板
        assertFalse(resolved.allows["diary.like"]!!)
        // 模板也没有 → 拒绝
        assertFalse(resolved.allows["child.edit"]!!)
        assertEquals(FamilyPermissionRules.SWITCHABLE_PERMS.size - 1, resolved.missingCells)
        assertEquals(FamilyPermissionRules.SWITCHABLE_PERMS.size, resolved.allows.size)
    }

    @Test
    fun capabilitiesDoesNotFoldRelativeIntoTemplateKidDefaults() {
        // 亲友既没有格子也没有模板行时不能继承 kid 的默认开项
        val template = mapOf("kid|diary.post" to true)
        val resolved = FamilyPermissionRules.capabilities(false, "relative", null, template)
        assertFalse(resolved.allows["diary.post"]!!)
    }

    @Test
    fun capabilitiesOwnerGetsAll() {
        val resolved = FamilyPermissionRules.capabilities(true, "parent", null, emptyMap())
        assertTrue(resolved.allows.values.all { it })
        assertEquals(0, resolved.missingCells)
    }

    // ------------------------------------------------------------------ 名称 / 宝宝档案

    @Test
    fun familyNameRequiresOneToTwentyChars() {
        assertEquals("小明家", FamilyName.normalizeAndValidate("  小明家 "))
        assertEquals(1005, failure { FamilyName.normalizeAndValidate(null) }.code)
        assertEquals(1005, failure { FamilyName.normalizeAndValidate("  ") }.code)
        assertEquals(1005, failure { FamilyName.normalizeAndValidate("名".repeat(21)) }.code)
        assertEquals("名".repeat(20), FamilyName.normalizeAndValidate("名".repeat(20)))
    }

    @Test
    fun childProfileRulesValidateNameBirthdayGender() {
        assertEquals("宝宝", ChildProfileRules.requireName(" 宝宝 "))
        assertEquals(1006, failure { ChildProfileRules.requireName("") }.code)
        assertEquals(1006, failure { ChildProfileRules.requireName("名".repeat(13)) }.code)

        val today = CivilDay.parse("2026-12-25")!!
        assertEquals("2025-06-01", ChildProfileRules.normalizeBirthday("2025-06-01", today))
        assertEquals("请填写宝宝生日",
            failure { ChildProfileRules.normalizeBirthday(" ", today) }.message)
        assertEquals("生日格式应为 YYYY-MM-DD",
            failure { ChildProfileRules.normalizeBirthday("2025-6-1", today) }.message)
        assertEquals("生日格式应为 YYYY-MM-DD",
            failure { ChildProfileRules.normalizeBirthday("2025-02-30", today) }.message)
        assertEquals("生日不能晚于今天",
            failure { ChildProfileRules.normalizeBirthday("2026-12-26", today) }.message)
        assertEquals("2026-12-25", ChildProfileRules.normalizeBirthday("2026-12-25", today))

        assertEquals("unknown", ChildProfileRules.normalizeGender(null))
        assertEquals("unknown", ChildProfileRules.normalizeGender("  "))
        assertEquals("male", ChildProfileRules.normalizeGender(" Male "))
        assertEquals("female", ChildProfileRules.normalizeGender("female"))
        assertEquals("unknown", ChildProfileRules.normalizeGender("其他"))
    }

    // ------------------------------------------------------------------ 删除策略

    @Test
    fun deletionDelayClampKeepsSevenToThirty() {
        assertEquals(7, FamilyDeletionPolicy.clampDelayDays(0))
        assertEquals(7, FamilyDeletionPolicy.clampDelayDays(6))
        assertEquals(10, FamilyDeletionPolicy.clampDelayDays(10))
        assertEquals(30, FamilyDeletionPolicy.clampDelayDays(31))
    }

    // ------------------------------------------------------------------ 邀请

    @Test
    fun inviteTypeValueRoleNormalization() {
        assertEquals("phone", InviteRules.normalizeType(" Phone "))
        assertEquals(1020, failure { InviteRules.normalizeType("wechat") }.code)

        assertEquals("13800138000", InviteRules.normalizeValue("phone", " +86 138-0013-8000 "))
        assertEquals("手机号格式不正确",
            failure { InviteRules.normalizeValue("phone", "12345") }.message)
        assertEquals("a.b@x.com", InviteRules.normalizeValue("email", " a.b@x.com "))
        assertEquals("邮箱格式不正确",
            failure { InviteRules.normalizeValue("email", "a@b") }.message)
        assertEquals("ZhangSan", InviteRules.normalizeValue("username", " ZhangSan "))
        assertEquals("用户名不存在",
            failure { InviteRules.normalizeValue("username", "u".repeat(33)) }.message)

        assertEquals("parent", InviteRules.normalizeRole(" Parent "))
        assertEquals(1021, failure { InviteRules.normalizeRole("owner") }.code)
    }

    @Test
    fun inviteeCheckCoversStatusExpiryAndIdentity() {
        val now = 1000L
        // 已被处理 → 5006
        assertEquals(5006, failure {
            InviteRules.requireInvitee(7L, "accepted", 7L, "phone", "13800138000", null, 2000L, now)
        }.code)
        // 已过期 → 4007
        assertEquals("邀请已过期，请让对方重新邀请", failure {
            InviteRules.requireInvitee(7L, "pending", 7L, "phone", "13800138000", null, now, now)
        }.message)
        // 已匹配账号：必须是发给我的
        InviteRules.requireInvitee(7L, "pending", 7L, "phone", "13800138000", null, 2000L, now)
        assertEquals(4007, failure {
            InviteRules.requireInvitee(8L, "pending", 7L, "phone", "13800138000", null, 2000L, now)
        }.code)
        // 预邀请：按身份标识匹配
        InviteRules.requireInvitee(7L, "pending", null, "phone", "13800138000",
            "13800138000", 2000L, now)
        assertEquals(4007, failure {
            InviteRules.requireInvitee(7L, "pending", null, "phone", "13800138000",
                "13900001111", 2000L, now)
        }.code)
        assertEquals(4007, failure {
            InviteRules.requireInvitee(7L, "pending", null, null, null, "x", 2000L, now)
        }.code)
    }
}
