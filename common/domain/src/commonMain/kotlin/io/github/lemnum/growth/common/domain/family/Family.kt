package io.github.lemnum.growth.common.domain.family

import io.github.lemnum.growth.common.domain.shared.DomainEvent
import io.github.lemnum.growth.common.domain.shared.DomainException

/**
 * 家庭聚合根：生命周期（active → frozen → purging）、创建者转让、成员变更与权限规则。
 *
 * <p>把原先散在 `FamilyService` / `FamilyDeletionService` / `MemberService` 里的状态判断与
 * 并发前置条件收回聚合：聚合只产出「待落库的写指令」（[FamilyMutation]）与领域事件，
 * 不直接碰持久化；仓储负责按顺序翻译成带 CAS 的既有 SQL，影响 0 行即抛领域异常回滚整批。
 *
 * <p>生命周期（对应三段式删除）：
 * ```
 * active  ──requestDelete(仅 owner, 名称确认 1022, 非重复 5009, 空家庭到期=now)──▶ frozen
 * frozen  ──cancelDelete──▶ active
 * frozen  ──confirmDelete(到期检查 3013 + 剩余秒)──▶ purging（移出全部成员、清零成员数、撤销邀请）
 * purging ──confirmDelete──▶ 幂等返回
 * ```
 */
class Family private constructor(
    private val familyId: Long,
    private var currentName: String,
    private var currentOwnerMemberId: Long,
    private var currentStatus: String,
    private var currentFreezeAt: Long?,
    private var currentPurgeAvailableAt: Long?,
    members: List<FamilyMember>,
) {

    private val memberList: MutableList<FamilyMember> = members.toMutableList()
    private val pendingMutations: MutableList<FamilyMutation> = mutableListOf()
    private val pendingEvents: MutableList<FamilyEvent> = mutableListOf()

    // ------------------------------------------------------------ 只读视图

    fun id(): Long = familyId

    fun name(): String = currentName

    fun ownerMemberId(): Long = currentOwnerMemberId

    fun status(): String = currentStatus

    fun freezeAt(): Long? = currentFreezeAt

    fun purgeAvailableAt(): Long? = currentPurgeAvailableAt

    fun members(): List<FamilyMember> = memberList.toList()

    fun frozen(): Boolean = currentStatus == "frozen"

    fun purging(): Boolean = currentStatus == "purging"

    /** 取走并清空待落库指令（仓储保存时调用；重建聚合后重新记录）。 */
    fun drainMutations(): List<FamilyMutation> {
        val copy = pendingMutations.toList()
        pendingMutations.clear()
        return copy
    }

    /** 取走并清空领域事件（用例层在事务提交后消费）。 */
    fun drainEvents(): List<FamilyEvent> {
        val copy = pendingEvents.toList()
        pendingEvents.clear()
        return copy
    }

    fun events(): List<FamilyEvent> = pendingEvents.toList()

    // ------------------------------------------------------------ 资料

    /**
     * 改家庭名 + 换封面（整包替换，`coverFileId == null` 表示清除封面）。
     *
     * @param coverOwned 封面图是否属于本家庭且状态正常（由用例层查端口后传入）
     * @param dayStart   东八区当天 0 点的毫秒时间戳，用于改名冷却 CAS
     * @return 这次是否真的改了名字（只换封面不消耗改名次数）
     */
    fun updateProfile(actor: MemberActor, rawName: String?, coverFileId: Long?,
                      coverOwned: Boolean, now: Long, dayStart: Long,
                      normalizeName: (String?) -> String = { FamilyName.normalizeAndValidate(it) }): Boolean {
        requireOwner(actor, "只有家庭创建者可以修改家庭名称与封面")
        // 归一化：由调用方追加敏感词等外部校验（创建者检查之后、封面校验之前）
        val trimmed = normalizeName(rawName)
        if (coverFileId != null && !coverOwned) {
            throw DomainException.validation(1028, "封面图片不存在或不属于这个家庭")
        }
        val renaming = trimmed != currentName
        pendingMutations.add(UpdateFamilyProfile(trimmed, coverFileId, now, if (renaming) dayStart else 0L))
        currentName = trimmed
        pendingEvents.add(FamilyProfileChanged(now, familyId, renaming))
        return renaming
    }

    /**
     * 转让创建者：仅创建者可发起，目标必须是 `parent` 的 active 成员（不能转给亲友或小孩）。
     */
    fun transferOwnership(actor: MemberActor, targetMemberId: Long, now: Long) {
        requireOwner(actor, "只有家庭创建者可以转让")
        if (targetMemberId == actor.memberId) {
            throw DomainException.validation(1023, "不能转让给自己")
        }
        val target = memberList.firstOrNull { it.memberId == targetMemberId }
            ?: throw DomainException.notFound(4008, "成员不存在或已离开该家庭")
        if (target.isOwner) {
            throw DomainException.validation(1023, "不能转让给自己")
        }
        if (target.role != "parent") {
            throw DomainException.forbidden(3011, "只能转让给家长，不能转给亲友或小孩")
        }
        pendingMutations.add(TransferFamilyOwner(actor.memberId, targetMemberId, now))
        currentOwnerMemberId = targetMemberId
        val updated = memberList.map {
            it.copy(isOwner = it.memberId == targetMemberId)
        }
        replaceMembers(updated)
        pendingEvents.add(FamilyOwnershipTransferred(now, familyId, actor.memberId, targetMemberId))
    }

    // ------------------------------------------------------------ 生命周期

    /**
     * 申请删除：`active → frozen`，进入冷静期（空家庭到期时刻 = now，跳过冷静期）。
     *
     * @param confirmName 用户输入的家庭名，必须与当前家庭名完全一致（去首尾空白后比）
     * @param emptyFamily 空家庭（无日记、无档案、无其他成员）
     * @param delayDays   配置的冷静期天数（聚合内夹在 7–30 之间）
     */
    fun requestDelete(actor: MemberActor, confirmName: String?, emptyFamily: Boolean,
                      delayDays: Int, now: Long): FamilyDeletionRequest {
        requireOwner(actor, "只有家庭创建者可以删除家庭")
        if (currentStatus == "frozen") {
            // 重复申请不该刷新冷静期：那会让"再点一次"变成"延长 7 天"，用户永远删不掉
            throw DomainException.conflict(5009, "该家庭已申请删除，请勿重复操作")
        }
        if (currentStatus != "active") {
            throw DomainException.conflict(5009, "家庭状态已变更，请刷新后重试")
        }
        val typed = confirmName?.trim() ?: ""
        if (typed != currentName) {
            throw DomainException.validation(1022, "家庭名称不一致，请输入「$currentName」以确认")
        }
        val availableAt = if (emptyFamily) {
            now
        } else {
            now + FamilyDeletionPolicy.clampDelayDays(delayDays) * FamilyDeletionPolicy.DAY_MILLIS
        }
        pendingMutations.add(FreezeFamily(now, availableAt, actor.userId))
        pendingMutations.add(RevokeFamilyInvites(now))
        currentStatus = "frozen"
        currentFreezeAt = now
        currentPurgeAvailableAt = availableAt
        pendingEvents.add(FamilyDeletionRequested(now, familyId, availableAt))
        return FamilyDeletionRequest(availableAt, emptyFamily)
    }

    /**
     * 撤销删除：`frozen → active`。不恢复被撤销的邀请。
     */
    fun cancelDelete(actor: MemberActor, now: Long) {
        requireOwner(actor, "只有家庭创建者可以撤销删除")
        if (currentStatus != "frozen") {
            throw DomainException.conflict(5009, "该家庭当前不在冷静期，无需撤销")
        }
        pendingMutations.add(UnfreezeFamily(now))
        currentStatus = "active"
        currentFreezeAt = null
        currentPurgeAvailableAt = null
        pendingEvents.add(FamilyDeletionCancelled(now, familyId))
    }

    /**
     * 二次确认：`frozen → purging`，并把全部成员移出。
     *
     * @return true 表示本次真正发起清理（产生写指令）；false 表示已在 purging（幂等返回）
     */
    fun confirmDelete(actor: MemberActor, now: Long): Boolean {
        requireOwner(actor, "只有家庭创建者可以删除家庭")
        if (currentStatus == "purging") {
            return false
        }
        if (currentStatus != "frozen") {
            throw DomainException.conflict(5009, "该家庭当前不在冷静期")
        }
        val availableAt = currentPurgeAvailableAt
        if (availableAt != null && availableAt > now) {
            val remaining = ((availableAt - now + 999) / 1000).toInt()
            throw DomainException.forbidden(3013, "冷静期还剩 $remaining 秒，暂时无法删除")
        }
        pendingMutations.add(ClaimFamilyForPurge(now))
        pendingMutations.add(EjectFamilyMembers(now))
        pendingMutations.add(ZeroFamilyMembers(now))
        pendingMutations.add(RevokeFamilyInvites(now))
        currentStatus = "purging"
        memberList.clear()
        pendingEvents.add(FamilyPurgeStarted(now, familyId))
        return true
    }

    // ------------------------------------------------------------ 成员管理

    /** 移除成员（仅创建者）：成员只能是"离开"，行保留。 */
    fun removeMember(actor: MemberActor, targetMemberId: Long, now: Long): FamilyMember {
        requireOwner(actor, "只有家庭创建者可以移除成员")
        val target = memberList.firstOrNull { it.memberId == targetMemberId }
            ?: throw DomainException.notFound(4008, "成员不存在或已离开该家庭")
        if (target.isOwner) {
            throw DomainException.forbidden(3010, "不能移除家庭创建者，请先转让或删除家庭")
        }
        pendingMutations.add(MarkFamilyMemberLeft(targetMemberId, "removed", "kicked", now,
            "该成员已不在这个家庭里"))
        memberList.removeAll { it.memberId == targetMemberId }
        pendingEvents.add(FamilyMemberLeft(now, familyId, targetMemberId, "kicked"))
        return target
    }

    /** 主动退出：创建者没有退出路径（只能转让或删除家庭）。 */
    fun leave(actor: MemberActor, now: Long) {
        if (actor.owner) {
            throw DomainException.forbidden(3010, "家庭创建者不能退出，请先转让或删除家庭")
        }
        pendingMutations.add(MarkFamilyMemberLeft(actor.memberId, "left", "left", now,
            "你已经不在这个家庭里了"))
        memberList.removeAll { it.memberId == actor.memberId }
        pendingEvents.add(FamilyMemberLeft(now, familyId, actor.memberId, "left"))
    }

    /**
     * 改成员角色（仅创建者）。创建者那一行不能在这里改（身份变更只能走转让）。
     *
     * @param knownRoles 本家庭角色表里的合法角色码
     */
    fun changeMemberRole(actor: MemberActor, targetMemberId: Long, roleCode: String?,
                         knownRoles: List<String>, now: Long) {
        requireOwner(actor, "只有家庭创建者可以修改成员角色")
        if (roleCode == null || roleCode.isBlank()) {
            throw DomainException.validation(1020, "请选择角色")
        }
        if (!knownRoles.contains(roleCode)) {
            throw DomainException.validation(1020, "角色不存在：$roleCode")
        }
        val target = memberList.firstOrNull { it.memberId == targetMemberId }
            ?: throw DomainException.notFound(4008, "成员不存在或已离开该家庭")
        if (target.isOwner) {
            throw DomainException.forbidden(3011, "创建者的身份变更请走转让，不能直接改角色")
        }
        pendingMutations.add(ChangeFamilyMemberRole(targetMemberId, roleCode))
        val updated = memberList.map {
            if (it.memberId == targetMemberId) it.copy(role = roleCode) else it
        }
        replaceMembers(updated)
        pendingEvents.add(FamilyMemberRoleChanged(now, familyId, targetMemberId, roleCode))
    }

    /** 写成员备注（仅创建者私有；空白归一成 null）。 */
    fun setMemberRemark(actor: MemberActor, targetMemberId: Long, rawRemark: String?, now: Long) {
        requireOwner(actor, "只有家庭创建者可以给成员备注")
        if (targetMemberId == actor.memberId) {
            // 自己那一行没有备注入口；允许的话，转让后这条备注会变成别人看不见的孤儿数据
            throw DomainException.validation(1020, "不能给自己写备注")
        }
        val normalized = RemarkRules.normalizeAndValidate(rawRemark)
        pendingMutations.add(ChangeFamilyMemberRemark(targetMemberId, normalized))
        val updated = memberList.map {
            if (it.memberId == targetMemberId) it.copy(remark = normalized) else it
        }
        replaceMembers(updated)
        pendingEvents.add(FamilyMemberRemarkChanged(now, familyId, targetMemberId))
    }

    // ------------------------------------------------------------ 内部

    private fun replaceMembers(updated: List<FamilyMember>) {
        memberList.clear()
        memberList.addAll(updated)
    }

    private fun requireOwner(actor: MemberActor, message: String) {
        if (!actor.owner) {
            throw DomainException.forbidden(3007, message)
        }
    }

    companion object {
        /** 从仓储行重建聚合（不产生任何写指令或事件）。 */
        @JvmStatic
        fun reconstruct(familyId: Long, name: String, ownerMemberId: Long, status: String,
                        freezeAt: Long?, purgeAvailableAt: Long?,
                        members: List<FamilyMember>): Family =
            Family(familyId, name, ownerMemberId, status, freezeAt, purgeAvailableAt, members)
    }
}

/** 删除冷静期的固定口径：天数是产品规则，不是可随意调的运维参数（读取时夹在 7–30 之间）。 */
object FamilyDeletionPolicy {

    const val DAY_MILLIS: Long = 24 * 3600_000L
    const val MIN_DELAY_DAYS: Int = 7
    const val MAX_DELAY_DAYS: Int = 30

    /** 把配置值夹在 7–30 之间：配置可被直接改库，"配置错了变成 0 天"是最不该发生的失败模式。 */
    @JvmStatic
    fun clampDelayDays(days: Int): Int = minOf(MAX_DELAY_DAYS, maxOf(MIN_DELAY_DAYS, days))
}

/** 申请删除的结果：到期时刻 + 是否空家庭（决定前端是否显示倒计时）。 */
data class FamilyDeletionRequest(
    val purgeAvailableAt: Long,
    val emptyFamily: Boolean,
)

/** 家庭成员/生命周期/资料变更的写指令：由仓储翻译成既有 Store 的带 CAS SQL。 */
sealed interface FamilyMutation

data class UpdateFamilyProfile(
    val name: String,
    val coverFileId: Long?,
    val now: Long,
    val dayStart: Long,
) : FamilyMutation

data class TransferFamilyOwner(
    val fromMemberId: Long,
    val toMemberId: Long,
    val now: Long,
) : FamilyMutation

data class FreezeFamily(
    val now: Long,
    val availableAt: Long,
    val by: Long,
) : FamilyMutation

class UnfreezeFamily(val now: Long) : FamilyMutation

class ClaimFamilyForPurge(val now: Long) : FamilyMutation

class EjectFamilyMembers(val now: Long) : FamilyMutation

class ZeroFamilyMembers(val now: Long) : FamilyMutation

data class RevokeFamilyInvites(val now: Long) : FamilyMutation

data class MarkFamilyMemberLeft(
    val memberId: Long,
    val status: String,
    val exitReason: String,
    val now: Long,
    val conflictMessage: String,
) : FamilyMutation

data class ChangeFamilyMemberRole(
    val memberId: Long,
    val roleCode: String,
) : FamilyMutation

data class ChangeFamilyMemberRemark(
    val memberId: Long,
    val remark: String?,
) : FamilyMutation

/** 家庭领域事件：进程内同步钩子，只带发生时刻与业务标识。 */
sealed interface FamilyEvent : DomainEvent {
    val familyId: Long
}

data class FamilyProfileChanged(
    override val occurredAt: Long,
    override val familyId: Long,
    val renamed: Boolean,
) : FamilyEvent

data class FamilyOwnershipTransferred(
    override val occurredAt: Long,
    override val familyId: Long,
    val fromMemberId: Long,
    val toMemberId: Long,
) : FamilyEvent

data class FamilyDeletionRequested(
    override val occurredAt: Long,
    override val familyId: Long,
    val purgeAvailableAt: Long,
) : FamilyEvent

data class FamilyDeletionCancelled(
    override val occurredAt: Long,
    override val familyId: Long,
) : FamilyEvent

data class FamilyPurgeStarted(
    override val occurredAt: Long,
    override val familyId: Long,
) : FamilyEvent

data class FamilyMemberLeft(
    override val occurredAt: Long,
    override val familyId: Long,
    val memberId: Long,
    val exitReason: String,
) : FamilyEvent

data class FamilyMemberRoleChanged(
    override val occurredAt: Long,
    override val familyId: Long,
    val memberId: Long,
    val role: String,
) : FamilyEvent

data class FamilyMemberRemarkChanged(
    override val occurredAt: Long,
    override val familyId: Long,
    val memberId: Long,
) : FamilyEvent
