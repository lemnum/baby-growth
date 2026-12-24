package io.github.lemnum.growth.common.domain.auth

import io.github.lemnum.growth.common.domain.shared.DomainException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class PasswordPolicyTest {

    private fun rejected(password: String?, username: String? = "alice"): DomainException =
        assertFailsWith<DomainException> { PasswordPolicy.validate(password, username) }

    @Test
    fun acceptsReasonablePasswords() {
        PasswordPolicy.validate("abcd1234", "alice")
        PasswordPolicy.validate("a".repeat(64), "alice")
        // 用户名尚未确定时跳过"不能同名"
        PasswordPolicy.validate("alice123", null)
        PasswordPolicy.validate("alice123", "")
    }

    @Test
    fun lengthBoundary() {
        assertEquals("密码需 8–64 位", rejected(null).message)
        assertEquals("密码需 8–64 位", rejected("abcd123").message)
        assertEquals("密码需 8–64 位", rejected("a".repeat(64) + "b").message)
    }

    @Test
    fun rejectsAllDigits() {
        val ex = rejected("12345678")
        assertEquals(1036, ex.code)
        assertEquals("密码不能全是数字", ex.message)
    }

    @Test
    fun rejectsWeakPasswordsIgnoringCase() {
        assertEquals("这个密码太常见了，换一个", rejected("Password").message)
        assertEquals("这个密码太常见了，换一个", rejected("Qwertyui").message)
        // 不在黑名单里的常见词仍然放行，避免规则扩张成"什么都不过"
        PasswordPolicy.validate("qwerty123456", "alice")
    }

    @Test
    fun rejectsPasswordSameAsUsernameIgnoringCase() {
        val ex = rejected("Alice123", "alice123")
        assertEquals(1036, ex.code)
        assertEquals("密码不能和用户名相同", ex.message)
    }
}
