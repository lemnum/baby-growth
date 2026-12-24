package io.github.lemnum.growth.common.domain.family

/**
 * 操作者（成员）在领域规则里的最小视图。
 *
 * <p>权限不变量（"是不是创建者""家庭是否可写"）在日记、家庭两个聚合里共用这一个值对象，
 * 不把 `Views.MemberView`（应用层读模型）拖进领域层。
 *
 * @param memberId 成员行 id
 * @param userId   账号 id
 * @param role     角色码（owner / parent / relative / kid）
 * @param owner    是否家庭创建者（与角色码冗余但数据库里是独立标记，原样带入）
 * @param active   家庭是否处于 active（冷静期 / 待清理时 false，此时整家只读）
 */
data class MemberActor(
    val memberId: Long,
    val userId: Long,
    val role: String,
    val owner: Boolean,
    val active: Boolean,
)
