package io.github.lemnum.growth.common.domain.diary

import io.github.lemnum.growth.common.domain.family.MemberActor
import io.github.lemnum.growth.common.domain.shared.DomainException
import io.github.lemnum.growth.common.domain.shared.DomainEvent

/**
 * 日记权限规则（详情页的 canEdit / canDelete 与写接口的鉴权共用一份，避免"按钮亮着、点了 403"）。
 *
 * <p>能编辑 = 本人 + 不在审核中 + 家庭可写（`active`）。驳回的可以改——这正是"驳回后重提"的入口。
 * <p>能删/能恢复 = 家庭可写 + （创建者直接过，或本人且 `diary.delete.own` 开关允许）。
 * 恢复复用删除同一条：权限与删除严格对称，否则"我删的，别人能悄悄恢复"。
 */
object DiaryAccessPolicy {

    @JvmStatic
    fun canEdit(authorUserId: Long, viewerUserId: Long, actor: MemberActor, diaryAuditing: Boolean): Boolean =
        actor.active && authorUserId == viewerUserId && !diaryAuditing

    @JvmStatic
    fun canModify(authorUserId: Long, viewerUserId: Long, actor: MemberActor, deleteOwnAllowed: Boolean): Boolean {
        if (!actor.active) {
            return false
        }
        if (actor.owner) {
            return true
        }
        return authorUserId == viewerUserId && deleteOwnAllowed
    }
}

/** 日记审核状态常量（与库里的取值一致，不能改名）。 */
object DiaryAuditStatus {
    const val PASS = "pass"
    const val AUDITING = "auditing"
    const val REJECT = "reject"
    const val MANUAL_NONE = "none"

    /** 总状态是否正在审核中（编辑会被 5003 拦下）。 */
    @JvmStatic
    fun isAuditing(status: String?): Boolean = AUDITING == status
}

sealed interface DiaryEvent : DomainEvent

data class DiaryPublished(
    override val occurredAt: Long,
    val diaryId: Long,
    val familyId: Long,
    val authorUserId: Long,
) : DiaryEvent

data class DiaryEdited(
    override val occurredAt: Long,
    val diaryId: Long,
    val titleChanged: Boolean,
    val textChanged: Boolean,
) : DiaryEvent
