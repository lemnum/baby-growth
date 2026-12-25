package io.github.lemnum.growth.common.domain.auth

/**
 * 账号聚合仓储（领域端口）。
 *
 * <p>身份凭证（openid / unionid / 手机号绑定）、登录票据与短信验证码属于登录编排的跨聚合读写，
 * 仍由用例层直接通过 `AuthStore` 完成；本端口只承载账号自身的加载与带 CAS 的状态落库。
 */
interface UserRepository {

    /** 按 id 加载（含密码凭证哈希）；不存在返回 null。 */
    fun find(userId: Long): User?

    /** 按用户名加载（登录与管理员查询用）；不存在返回 null。 */
    fun findByUsername(username: String): User?

    fun existsByUsername(username: String): Boolean

    /** 按序落库聚合记录的写指令；用户名占用抛 5012、只能改一次失败抛 3016。 */
    fun save(user: User)
}
