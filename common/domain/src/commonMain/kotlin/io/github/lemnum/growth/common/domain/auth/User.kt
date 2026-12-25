package io.github.lemnum.growth.common.domain.auth

import io.github.lemnum.growth.common.domain.shared.DomainEvent
import io.github.lemnum.growth.common.domain.shared.DomainException

/**
 * 账号聚合根：用户名 / 昵称 / 状态 / 密码凭证 / 会话版本号。
 *
 * <p>把散在 `UserProfileService` 与 `AccountCredentialService` 里的账号规则收回聚合：
 * 改昵称与改用户名走同一份值对象（[Nickname] / [Username]），设密码或改密码先校验原密码再套
 * [PasswordPolicy]；密码哈希由应用层 `PasswordHasher` 通过函数传入，领域层不依赖任何加密库。
 *
 * <p>写操作只记录「待落库指令」（[UserMutation]），由仓储翻译成 `AuthStore` 的既有写语句。
 * 用户名唯一性与"只能改一次"依赖数据库状态，由仓储在保存时按既有顺序校验（占用 5012、改过 3016）。
 */
class User private constructor(
    private val userId: Long,
    private var currentUsername: String,
    private var currentNickname: String,
    private var currentStatus: String,
    private var currentTokenVersion: Int,
    private var currentPasswordHash: String?,
) {

    private val pendingMutations: MutableList<UserMutation> = mutableListOf()
    private val pendingEvents: MutableList<UserEvent> = mutableListOf()

    fun id(): Long = userId

    fun username(): String = currentUsername

    fun nickname(): String = currentNickname

    fun status(): String = currentStatus

    fun tokenVersion(): Int = currentTokenVersion

    fun passwordHash(): String? = currentPasswordHash

    fun hasPassword(): Boolean = currentPasswordHash != null

    fun active(): Boolean = currentStatus == "active"

    fun pending(): Boolean = currentStatus == "pending"

    fun disabled(): Boolean = currentStatus == "disabled"

    fun drainMutations(): List<UserMutation> {
        val copy = pendingMutations.toList()
        pendingMutations.clear()
        return copy
    }

    fun drainEvents(): List<UserEvent> {
        val copy = pendingEvents.toList()
        pendingEvents.clear()
        return copy
    }

    // ------------------------------------------------------------ 行为

    /** 改昵称：格式与长度在 [Nickname] 里校验（敏感词由应用层追加）。 */
    fun changeNickname(raw: String?): String {
        val normalized = Nickname.normalizeAndValidate(raw)
        if (normalized != currentNickname) {
            pendingMutations.add(ChangeNickname(normalized))
            currentNickname = normalized
        }
        return normalized
    }

    /**
     * 改用户名：格式归一化 + 校验；是否与当前名不同会写入写指令，供仓储决定要不要查重。
     * 只能改一次的窗口由 `AuthStore.updateUsername` 的 CAS 保证。
     */
    fun changeUsername(raw: String?, now: Long): String {
        val normalized = Username.normalizeAndValidate(raw)
        val differs = normalized != currentUsername
        pendingMutations.add(ChangeUsername(normalized, differs, now))
        currentUsername = normalized
        pendingEvents.add(UserProfileChanged(now, userId, normalized, differs))
        return normalized
    }

    /**
     * 设置或修改密码。
     *
     * @param hasExisting        库里是否已有密码凭证
     * @param oldPassword        用户提交的原密码（首次设置可为空）
     * @param oldPasswordMatches 应用层用 [PasswordHasher] 比对原密码的结果
     * @param newPassword        新密码明文（校验完即丢弃，只把哈希写进指令）
     * @param hash               应用层的哈希函数（领域层不依赖加密库）
     */
    fun setPassword(hasExisting: Boolean, oldPassword: String?, oldPasswordMatches: Boolean,
                    newPassword: String?, hash: (String) -> String, now: Long) {
        // 先校验新密码（1036），再验原密码（1035）——与改造前的失败优先级一致
        PasswordPolicy.validate(newPassword, currentUsername)
        if (hasExisting && (oldPassword == null || oldPassword.isBlank() || !oldPasswordMatches)) {
            // 已设过密码时必须验原密码，否则拿到别人登录态的人就能直接改密
            throw DomainException.validation(1035, "原密码不正确")
        }
        val hashed = hash(newPassword!!)
        pendingMutations.add(SetUserPassword(hashed, now))
        currentPasswordHash = hashed
        pendingEvents.add(UserPasswordChanged(now, userId, hasExisting))
    }

    /** 停用（自助注销与后台封禁同一状态）：幂等，已停用返回 false 且不产生写指令。 */
    fun disable(now: Long): Boolean {
        if (currentStatus == "disabled") {
            return false
        }
        pendingMutations.add(DisableUser(now))
        currentStatus = "disabled"
        pendingEvents.add(UserStatusChanged(now, userId, "disabled"))
        return true
    }

    /** 激活（pending → active，或管理员把停用账号恢复）：已 active 返回 false。 */
    fun activate(now: Long): Boolean {
        if (currentStatus == "active") {
            return false
        }
        pendingMutations.add(ActivateUser(now))
        currentStatus = "active"
        pendingEvents.add(UserStatusChanged(now, userId, "active"))
        return true
    }

    /** 递增会话版本号（换绑微信 / 踢旧会话）：旧 token 下一个请求即失效。 */
    fun bumpTokenVersion(now: Long) {
        pendingMutations.add(BumpUserTokenVersion(now))
        currentTokenVersion += 1
        pendingEvents.add(UserTokenVersionBumped(now, userId, currentTokenVersion))
    }

    companion object {
        @JvmStatic
        fun reconstruct(userId: Long, username: String, nickname: String, status: String,
                        tokenVersion: Int, passwordHash: String?): User =
            User(userId, username, nickname, status, tokenVersion, passwordHash)
    }
}

sealed interface UserMutation

data class ChangeNickname(val nickname: String) : UserMutation

data class ChangeUsername(val username: String, val differsFromCurrent: Boolean, val now: Long) : UserMutation

data class SetUserPassword(val hashedPassword: String, val now: Long) : UserMutation

data class ActivateUser(val now: Long) : UserMutation

data class DisableUser(val now: Long) : UserMutation

data class BumpUserTokenVersion(val now: Long) : UserMutation

sealed interface UserEvent : DomainEvent {
    val userId: Long
}

data class UserProfileChanged(
    override val occurredAt: Long,
    override val userId: Long,
    val username: String,
    val usernameChanged: Boolean,
) : UserEvent

data class UserPasswordChanged(
    override val occurredAt: Long,
    override val userId: Long,
    val wasExisting: Boolean,
) : UserEvent

data class UserStatusChanged(
    override val occurredAt: Long,
    override val userId: Long,
    val status: String,
) : UserEvent

data class UserTokenVersionBumped(
    override val occurredAt: Long,
    override val userId: Long,
    val tokenVersion: Int,
) : UserEvent
