package io.github.lemnum.growth.common.domain.family

/**
 * 家庭成员实体（家庭聚合内的一致边界）。
 *
 * @param memberId 成员行 id
 * @param userId   账号 id
 * @param role     角色码（parent / relative / kid 等，来自本家庭角色表）
 * @param isOwner  是否家庭创建者（与 `family.owner_member_id` 对齐，不是 role）
 * @param remark   创建者私有的成员备注，可空
 * @param joinedAt 加入时刻（epoch 毫秒）
 */
data class FamilyMember(
    val memberId: Long,
    val userId: Long,
    val role: String,
    val isOwner: Boolean,
    val remark: String?,
    val joinedAt: Long,
)
