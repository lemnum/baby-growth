package io.github.lemnum.growth.common.domain.family

import io.github.lemnum.growth.common.domain.shared.DomainException

/**
 * 邀请规则与状态校验：对象类型/标识归一化、有效期口径、被邀请人校验。
 *
 * <p>邀请是单点定向的：一条记录对应一个具体对象，接受一次即作废（`pending → accepted`）。
 * 状态写入的 CAS 仍在持久化层（`InviteStore`），这里收敛的是"什么算合法输入、谁能处理这条邀请"。
 */
object InviteRules {

    /** 邀请有效期：7 天是产品口径，不是运维参数。 */
    @JvmField
    val INVITE_TTL_MILLIS: Long = 7L * 24 * 60 * 60 * 1000

    /** 回执窗口：只回看最近 30 天（覆盖 7 天有效 + 一阵子后才想起来看）。 */
    @JvmField
    val SENT_HISTORY_MILLIS: Long = 30L * 24 * 60 * 60 * 1000

    /** 回执条数上限：家庭上限 8 人，30 天内发不出 50 条，这个值只是兜底。 */
    @JvmField
    val SENT_HISTORY_LIMIT: Int = 50

    private val PHONE = Regex("^1[3-9]\\d{9}$")
    private val EMAIL = Regex("^[\\w.+-]+@[\\w-]+(\\.[\\w-]+)+$")

    @JvmStatic
    fun normalizeType(type: String?): String {
        val value = type?.trim()?.lowercase() ?: ""
        return when (value) {
            "phone", "email", "username" -> value
            else -> throw DomainException.validation(1020, "被邀请对象类型只能是手机号、用户名或邮箱")
        }
    }

    /**
     * 归一化被邀请对象标识：手机号去空格与 +86 前缀，邮箱与用户名保持原样
     * （擅自小写会匹配不到库里大写绑定的邮箱；用户名大小写敏感）。
     */
    @JvmStatic
    fun normalizeValue(type: String, raw: String?): String {
        var value = raw?.trim() ?: ""
        if (value.isEmpty()) {
            throw DomainException.validation(1020, "请填写被邀请人的手机号、用户名或邮箱")
        }
        if (type == "phone") {
            if (value.startsWith("+86")) {
                value = value.substring(3)
            }
            value = value.replace(" ", "").replace("-", "")
            if (!PHONE.matches(value)) {
                throw DomainException.validation(1020, "手机号格式不正确")
            }
            return value
        }
        if (type == "email") {
            if (!EMAIL.matches(value)) {
                throw DomainException.validation(1020, "邮箱格式不正确")
            }
            return value
        }
        if (value.length > 32) {
            throw DomainException.validation(1020, "用户名不存在")
        }
        return value
    }

    @JvmStatic
    fun normalizeRole(role: String?): String {
        val value = role?.trim()?.lowercase() ?: ""
        return when (value) {
            "parent", "relative", "kid" -> value
            else -> throw DomainException.validation(1021, "预设角色只能是家长、亲友或小孩")
        }
    }

    /**
     * 校验"这条邀请是不是发给我的、还能不能处理"。
     *
     * <p>不是我的话一律 4007（而不是 403）：告诉调用方"这条邀请确实存在"等于确认了
     * 一个 inviteId 的有效性（自增可遍历）。
     *
     * @param matchedIdentifier 预邀请（邀请时对方未注册）按身份标识匹配时，当前用户对应标识渠道的值；
     *                          已匹配账号的邀请传 null
     */
    @JvmStatic
    fun requireInvitee(userId: Long, status: String?, inviteeUserId: Long?, inviteeType: String?,
                       inviteeValue: String?, matchedIdentifier: String?, expireAt: Long, now: Long) {
        if (status != "pending") {
            throw DomainException.conflict(5006, "该邀请已被处理，请刷新后重试")
        }
        if (expireAt <= now) {
            throw DomainException.notFound(4007, "邀请已过期，请让对方重新邀请")
        }
        if (inviteeUserId != null) {
            if (inviteeUserId != userId) {
                throw DomainException.notFound(4007, "邀请不存在或已失效")
            }
            return
        }
        if (inviteeType != "phone" && inviteeType != "email") {
            throw DomainException.notFound(4007, "邀请不存在或已失效")
        }
        if (matchedIdentifier == null || matchedIdentifier != inviteeValue) {
            throw DomainException.notFound(4007, "邀请不存在或已失效")
        }
    }
}
