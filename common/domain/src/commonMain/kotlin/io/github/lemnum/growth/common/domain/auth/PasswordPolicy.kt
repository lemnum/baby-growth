package io.github.lemnum.growth.common.domain.auth

import io.github.lemnum.growth.common.domain.shared.DomainException

/**
 * 密码规则（400/1036）：长度 8–64 位、不能全是数字、不在常见弱密码表里、不能与用户名相同。
 *
 * <p>不做复杂度强制（大小写 + 符号）——那只会让人写 `Password1!` 然后贴在显示器上。
 * 挡掉"一眼可猜"的，剩下的靠长度和登录限流。
 *
 * <p>规则放在领域层：注册、设置密码、改密码三个入口共用同一份判断，避免某个入口少校一条。
 */
object PasswordPolicy {

    const val MIN_LENGTH: Int = 8
    const val MAX_LENGTH: Int = 64

    /** 弱密码黑名单：常见到必须直接拒绝的样例。 */
    private val WEAK_PASSWORDS: Set<String> = setOf(
        "12345678", "123456789", "1234567890", "password", "passw0rd",
        "qwertyui", "abc12345", "admin123", "iloveyou", "88888888",
    )

    /**
     * 校验明文密码；不合法直接抛 400/1036。
     *
     * @param password 明文密码
     * @param username 账号名（可为 null / 空：尚未确定用户名时跳过"不能同名"这一条）
     */
    @JvmStatic
    fun validate(password: String?, username: String?) {
        if (password == null || password.length < MIN_LENGTH || password.length > MAX_LENGTH) {
            throw DomainException(1036, "密码需 $MIN_LENGTH–$MAX_LENGTH 位")
        }
        if (password.all { it.isDigit() }) {
            throw DomainException(1036, "密码不能全是数字")
        }
        if (password.lowercase() in WEAK_PASSWORDS) {
            throw DomainException(1036, "这个密码太常见了，换一个")
        }
        // 密码等于用户名，等于没设——而且它是最容易被猜到的组合
        if (!username.isNullOrEmpty() && username.equals(password, ignoreCase = true)) {
            throw DomainException(1036, "密码不能和用户名相同")
        }
    }
}
