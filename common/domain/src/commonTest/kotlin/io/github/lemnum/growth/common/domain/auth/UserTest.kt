package io.github.lemnum.growth.common.domain.auth

import io.github.lemnum.growth.common.domain.shared.DomainErrorKind
import io.github.lemnum.growth.common.domain.shared.DomainException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class UserTest {

    private val now = 1_760_000_000_000L

    private fun user(status: String = "active", hash: String? = null): User =
        User.reconstruct(7L, "user_12345678", "小明妈妈", status, 2, hash)

    private fun failure(block: () -> Unit): DomainException =
        assertFailsWith<DomainException> { block() }

    // ------------------------------------------------------------------ 值对象

    @Test
    fun usernameRules() {
        assertEquals("abc_123", Username.normalizeAndValidate("  ABC_123 "))
        assertEquals(1032, failure { Username.normalizeAndValidate("abc") }.code)
        assertEquals(1032, failure { Username.normalizeAndValidate("a".repeat(21)) }.code)
        assertEquals(1032, failure { Username.normalizeAndValidate("中文名字") }.code)
        assertEquals(1032, failure { Username.normalizeAndValidate(null) }.code)
    }

    @Test
    fun nicknameRules() {
        assertEquals("小明妈妈", Nickname.normalizeAndValidate("  小明妈妈 "))
        assertEquals("昵称不能为空", failure { Nickname.normalizeAndValidate("   ") }.message)
        assertEquals("昵称不能为空", failure { Nickname.normalizeAndValidate(null) }.message)
        assertEquals("昵称最多 20 个字", failure { Nickname.normalizeAndValidate("名".repeat(21)) }.message)
        assertEquals("名".repeat(20), Nickname.normalizeAndValidate("名".repeat(20)))
    }

    @Test
    fun phoneNumberRules() {
        assertTrue(PhoneNumber.isValid("13800138000"))
        assertFalse(PhoneNumber.isValid("12800138000"))
        assertFalse(PhoneNumber.isValid("1380013800"))
        assertFalse(PhoneNumber.isValid(null))
        assertEquals(1002, failure { PhoneNumber.requireValid("123") }.code)
        assertEquals("138****8000", PhoneNumber.mask("13800138000"))
        assertEquals("***", PhoneNumber.mask("123"))
    }

    // ------------------------------------------------------------------ 资料

    @Test
    fun changeNicknameRecordsMutationOnlyWhenChanged() {
        val u = user()
        assertEquals("新昵称", u.changeNickname(" 新昵称 "))
        assertEquals("新昵称", u.nickname())
        assertEquals("新昵称", (u.drainMutations().single() as ChangeNickname).nickname)

        // 相同昵称不产生写指令
        u.changeNickname("新昵称")
        assertTrue(u.drainMutations().isEmpty())
    }

    @Test
    fun changeUsernameNormalizesAndMarksDifference() {
        val u = user()
        assertEquals("new_name", u.changeUsername(" NEW_NAME ", now))
        val m = u.drainMutations().single() as ChangeUsername
        assertEquals("new_name", m.username)
        assertTrue(m.differsFromCurrent)
        assertEquals(now, m.now)

        // 改成与当前相同的名字：仍要经过仓储的"只能改一次"CAS，但不必查重
        u.changeUsername("new_name", now)
        val same = u.drainMutations().single() as ChangeUsername
        assertFalse(same.differsFromCurrent)
    }

    // ------------------------------------------------------------------ 密码

    @Test
    fun setPasswordFirstTimeNeedsNoOldPassword() {
        val u = user()
        var hashCalls = 0
        u.setPassword(false, null, false, "Kx9mQp2z", { raw ->
            hashCalls++
            "hashed:" + raw
        }, now)
        assertEquals(1, hashCalls)
        assertEquals("hashed:Kx9mQp2z", u.passwordHash())
        assertTrue(u.hasPassword())
        val m = u.drainMutations().single() as SetUserPassword
        assertEquals("hashed:Kx9mQp2z", m.hashedPassword)
    }

    @Test
    fun setPasswordValidatesNewPasswordBeforeOldPassword() {
        val u = user(hash = "old-hash")
        // 新密码太短（1036）优先于原密码不对（1035）
        val ex = failure {
            u.setPassword(true, null, false, "123", { raw -> "H:" + raw }, now)
        }
        assertEquals(1036, ex.code)
        assertTrue(u.drainMutations().isEmpty())
        // 新密码合法、原密码不对 → 1035，且不应调用哈希函数
        var hashCalls = 0
        val ex2 = failure {
            u.setPassword(true, "wrong", false, "Kx9mQp2z", { raw ->
                hashCalls++
                "H:" + raw
            }, now)
        }
        assertEquals(1035, ex2.code)
        assertEquals(DomainErrorKind.VALIDATION, ex2.kind)
        assertEquals(0, hashCalls)
    }

    @Test
    fun setPasswordRejectsPasswordEqualToUsername() {
        val u = user()
        val ex = failure {
            u.setPassword(false, null, false, "user_12345678", { raw -> "H:" + raw }, now)
        }
        assertEquals(1036, ex.code)
        assertEquals("密码不能和用户名相同", ex.message)
    }

    @Test
    fun setPasswordWithCorrectOldPasswordSucceeds() {
        val u = user(hash = "old-hash")
        u.setPassword(true, "oldpass123", true, "newpass123", { raw -> "H:" + raw }, now)
        assertEquals("H:newpass123", u.passwordHash())
        val m = u.drainMutations().single() as SetUserPassword
        assertEquals(now, m.now)
    }

    // ------------------------------------------------------------------ 状态 / 版本号

    @Test
    fun disableIsIdempotent() {
        val u = user()
        assertTrue(u.disable(now))
        assertTrue(u.disabled())
        assertEquals(now, (u.drainMutations().single() as DisableUser).now)

        assertFalse(u.disable(now + 1))
        assertTrue(u.drainMutations().isEmpty())
    }

    @Test
    fun activateOnlyWhenNotActive() {
        val active = user()
        assertFalse(active.activate(now))
        assertTrue(active.drainMutations().isEmpty())

        val pending = user("pending")
        assertTrue(pending.activate(now))
        assertTrue(pending.active())
        assertTrue(pending.drainMutations().single() is ActivateUser)
    }

    @Test
    fun bumpTokenVersionIncrementsAndRecords() {
        val u = user()
        u.bumpTokenVersion(now)
        assertEquals(3, u.tokenVersion())
        assertTrue(u.drainMutations().single() is BumpUserTokenVersion)
    }

    @Test
    fun reconstructWithoutPasswordHasNoCredential() {
        assertNull(user().passwordHash())
        assertFalse(user().hasPassword())
    }
}
