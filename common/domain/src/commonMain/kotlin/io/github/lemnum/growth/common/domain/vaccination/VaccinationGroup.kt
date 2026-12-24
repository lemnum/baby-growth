package io.github.lemnum.growth.common.domain.vaccination

import io.github.lemnum.growth.common.domain.shared.CivilDay
import io.github.lemnum.growth.common.domain.shared.DomainEvent
import io.github.lemnum.growth.common.domain.shared.DomainException

/**
 * 接种计划的一条剂次（聚合内实体）。
 *
 * <p>只带"状态流转 + 计划日派生"需要的字段，不携带接入方读模型里的展示字段
 * （疫苗名称、类别、是否免费…）。[plannedOn] 是库里的**原始**绝对日期列（可为空 = 跟着生日走的偏移量），
 * [doseAgeMonth] 是目录的剂次月龄：两者合起来才能推出"这一剂该哪天打"。
 *
 * <p>[itemId] 是持久化后回填的行号；新建、尚未落库时可以是任意负数占位（本聚合不做新增编排）。
 */
data class VaccineDoseEntry(
    val itemId: Long,
    val doseNo: Int,
    val status: String,
    val source: String,
    val title: String,
    val plannedOn: String?,
    val offsetDays: Int,
    val doseAgeMonth: Int?,
    val vaccinatedOn: String?,
    val place: String?,
    val note: String?,
    val skipReason: String?,
) {
    /** 计划日：绝对日期优先，其次"生日 + 剂次月龄 + 偏移天数"；都推不出 → null（未安排）。 */
    fun plannedDay(birthday: CivilDay?): CivilDay? {
        if (plannedOn != null) {
            return CivilDay.parse(plannedOn)
        }
        if (birthday == null || doseAgeMonth == null) {
            return null
        }
        return birthday.plusMonths(doseAgeMonth).plusDays(offsetDays)
    }
}

/** 聚合记录的一次持久化指令：仓储按顺序执行，任何一步 CAS 失败就整体回滚。 */
enum class DoseMutationType {
    MARK_DONE,
    UNDO_DONE,
    MARK_SKIPPED,
    UNSKIP,
    /** 改绝对计划日（同时写入 offset_days）：`updatePlan`。 */
    UPDATE_PLAN,
    /** 只加偏移量：`shiftOffset`。 */
    SHIFT_OFFSET,
    SOFT_DELETE,
    SOFT_DELETE_GROUP,
}

/**
 * 一次写指令。
 *
 * <p>字段是数据库写方法参数的语义并集（不是"命令对象"）：领域层决定**做什么**，
 * 仓储把它翻译成带 CAS 条件的 UPDATE；[fromStatus] 是必须比对的原状态。
 */
data class DoseMutation(
    val type: DoseMutationType,
    val itemId: Long,
    val doseNo: Int,
    val groupKey: String?,
    val actorUserId: Long,
    val now: Long,
    val fromStatus: String?,
    val vaccinatedOn: String?,
    val place: String?,
    val note: String?,
    val skipReason: String?,
    val plannedOn: String?,
    val offsetDays: Int,
    val deltaDays: Int,
)

/** 顺延结果里被挪动的一剂（新计划日由聚合按规则算好）。 */
data class ShiftedDose(val itemId: Long, val plannedOn: String)

/** 状态机执行结果：`diffDays=0` 且 `shifted` 为空表示这一次没产生任何写操作。 */
data class RescheduleOutcome(val diffDays: Int, val shifted: List<ShiftedDose>)

/** 移除结果：整组移除时 `deletedCount` 是实际移除的行数、`doseNos` 升序。 */
data class RemovalOutcome(val deletedCount: Int, val doseNos: List<Int>, val skippedCount: Int)

/** 400/1057 的载荷：点名缺的是哪一针，前端据此直接打开该剂的记录弹层。 */
data class VaccinationGapInfo(val itemId: Long, val doseNo: Int, val title: String)

/** 400/1057 的响应体形状：`data.firstGap`。 */
data class VaccinationOrderBlock(val firstGap: VaccinationGapInfo)

sealed interface VaccinationEvent : DomainEvent

data class VaccinationDoseMarked(
    override val occurredAt: Long,
    val familyId: Long,
    val childId: Long,
    val itemId: Long,
    val doseNo: Int,
    val fromStatus: String,
) : VaccinationEvent

data class VaccinationDoseUndone(
    override val occurredAt: Long,
    val familyId: Long,
    val childId: Long,
    val itemId: Long,
    val doseNo: Int,
) : VaccinationEvent

data class VaccinationDoseSkipped(
    override val occurredAt: Long,
    val familyId: Long,
    val childId: Long,
    val itemId: Long,
    val doseNo: Int,
) : VaccinationEvent

data class VaccinationDoseUnskipped(
    override val occurredAt: Long,
    val familyId: Long,
    val childId: Long,
    val itemId: Long,
    val doseNo: Int,
) : VaccinationEvent

data class VaccinationDoseRescheduled(
    override val occurredAt: Long,
    val familyId: Long,
    val childId: Long,
    val itemId: Long,
    val doseNo: Int,
    val diffDays: Int,
    val shiftedCount: Int,
) : VaccinationEvent

data class VaccinationDoseRemoved(
    override val occurredAt: Long,
    val familyId: Long,
    val childId: Long,
    val itemId: Long,
    val doseNo: Int,
) : VaccinationEvent

data class VaccinationGroupRemoved(
    override val occurredAt: Long,
    val familyId: Long,
    val childId: Long,
    val groupKey: String,
    val deletedCount: Int,
) : VaccinationEvent

/**
 * 同组剂次聚合根：**接种状态机 + 剂次顺序不变量 + 计划日平移**的唯一归属。
 *
 * <p>聚合以"一组同 [groupKey] 的未删剂次"为边界（顺序约束、日期平移、整组删除都只按它走，
 * 不按 `scheme_id` 回推）；调用方一次只做一次状态迁移，行为成功后通过 [mutations] 交给仓储落库。
 *
 * <p>**并发**：状态迁移的 CAS 条件是"提交那一刻的库内状态"；聚合按"加载时的快照"做规则判定，
 * 仓储执行 UPDATE 影响 0 行时抛 `409/5022`，由调用方提示刷新重试。规则判定与持久化分开，
 * 聚合本身不碰数据库、不感知 SQL。
 *
 * <p>**异常**：全部抛 [DomainException]（业务码与文案沿用现有契约），不依赖任何框架类型。
 */
class VaccinationGroup private constructor(
    val familyId: Long,
    val childId: Long,
    val groupKey: String,
    val birthday: CivilDay?,
    private val entries: MutableList<VaccineDoseEntry>,
) {

    private val events = mutableListOf<VaccinationEvent>()
    private val mutations = mutableListOf<DoseMutation>()
    private val removedItemIds = mutableSetOf<Long>()

    companion object {
        /** 从持久化行重建聚合（重建清空事件，不产生任何待落库指令）。 */
        @JvmStatic
        fun reconstruct(
            familyId: Long,
            childId: Long,
            groupKey: String,
            birthday: CivilDay?,
            entries: List<VaccineDoseEntry>,
        ): VaccinationGroup = VaccinationGroup(familyId, childId, groupKey, birthday, entries.toMutableList())

        private const val STATUS_PENDING = "pending"
        private const val STATUS_DONE = "done"
        private const val STATUS_SKIPPED = "skipped"

        private const val PLACE_MAX = 40
        private const val NOTE_MAX = 200
        private const val SKIP_REASON_MAX = 40
    }

    /** 当前未删条目（按加载顺序）。 */
    fun entries(): List<VaccineDoseEntry> = entries.filter { it.itemId !in removedItemIds }

    fun entryOf(itemId: Long): VaccineDoseEntry? = entries.firstOrNull { it.itemId == itemId }

    fun entryByDoseNo(doseNo: Int): VaccineDoseEntry? = entries.firstOrNull { it.doseNo == doseNo }

    /** 尚未落库的写指令（按发生顺序）。 */
    fun mutations(): List<DoseMutation> = mutations.toList()

    /** 取出并清空写指令：仓储保存时调用，避免重复执行同一批指令。 */
    fun drainMutations(): List<DoseMutation> {
        val drained = mutations.toList()
        mutations.clear()
        return drained
    }

    /** 本次聚合生命周期内产生的领域事件（同步钩子，不落库）。 */
    fun events(): List<VaccinationEvent> = events.toList()

    fun drainEvents(): List<VaccinationEvent> {
        val drained = events.toList()
        events.clear()
        return drained
    }

    // ------------------------------------------------------------------ 状态机

    /**
     * 标记已接种（`pending/skipped/done → done`）。
     *
     * <p>前置剂次必须全部处理过（`done` 或 `skipped`），否则 1057 并点名第一个缺口；
     * 接种日不早于生日、不晚于今天（1047）；地点/备注超长 1053。
     */
    fun markDone(
        itemId: Long,
        vaccinatedOn: String?,
        place: String?,
        note: String?,
        actorUserId: Long,
        today: CivilDay,
        now: Long,
    ) {
        val entry = requireEntry(itemId)
        val from = entry.status
        if (from != STATUS_PENDING && from != STATUS_SKIPPED && from != STATUS_DONE) {
            throw DomainException.validation(1054, "这一剂的状态不支持标记为已接种")
        }
        requirePrefixClear(entry)
        val day = VaccinePlanCalculator.requireVaccinatedDay(vaccinatedOn, birthday, today)
        val cleanPlace = VaccinePlanCalculator.requireText(place, PLACE_MAX, "接种地点")
        val cleanNote = VaccinePlanCalculator.requireText(note, NOTE_MAX, "备注")
        replaceEntry(
            entry.copy(
                status = STATUS_DONE,
                vaccinatedOn = day.iso(),
                place = cleanPlace,
                note = cleanNote,
                skipReason = null,
            ),
        )
        mutations.add(
            DoseMutation(
                type = DoseMutationType.MARK_DONE,
                itemId = itemId,
                doseNo = entry.doseNo,
                groupKey = groupKey,
                actorUserId = actorUserId,
                now = now,
                fromStatus = from,
                vaccinatedOn = day.iso(),
                place = cleanPlace,
                note = cleanNote,
                skipReason = null,
                plannedOn = null,
                offsetDays = 0,
                deltaDays = 0,
            ),
        )
        events.add(VaccinationDoseMarked(now, familyId, childId, itemId, entry.doseNo, from))
    }

    /**
     * 撤销接种（`done → pending`）：同组后面不能有已接种的剂次，否则 1057 指向最近的那一剂。
     */
    fun undoDone(itemId: Long, actorUserId: Long, now: Long) {
        val entry = requireEntry(itemId)
        if (entry.status != STATUS_DONE) {
            throw DomainException.validation(1054, "这一剂没有接种记录可撤销")
        }
        requireNothingDoneAfter(entry)
        replaceEntry(
            entry.copy(status = STATUS_PENDING, vaccinatedOn = null, place = null, note = null),
        )
        mutations.add(
            DoseMutation(
                type = DoseMutationType.UNDO_DONE,
                itemId = itemId,
                doseNo = entry.doseNo,
                groupKey = groupKey,
                actorUserId = actorUserId,
                now = now,
                fromStatus = STATUS_DONE,
                vaccinatedOn = null,
                place = null,
                note = null,
                skipReason = null,
                plannedOn = null,
                offsetDays = 0,
                deltaDays = 0,
            ),
        )
        events.add(VaccinationDoseUndone(now, familyId, childId, itemId, entry.doseNo))
    }

    /**
     * 标记不接种（`pending → skipped`）。
     *
     * <p>已接种的剂次不能直接改不接种（1054：先撤销接种记录）；`skipped → skipped` 重复提交
     * 按成功返回、不产生写操作（用户只是又点了一次）。
     */
    fun skip(itemId: Long, skipReason: String?, actorUserId: Long, now: Long) {
        val entry = requireEntry(itemId)
        if (entry.status == STATUS_DONE) {
            throw DomainException.validation(1054, "已接种的剂次请先撤销接种记录，再标记为不接种")
        }
        if (entry.status == STATUS_SKIPPED) {
            return
        }
        if (entry.status != STATUS_PENDING) {
            throw DomainException.validation(1054, "这一剂的状态不支持标记为不接种")
        }
        val reason = VaccinePlanCalculator.requireText(skipReason, SKIP_REASON_MAX, "不接种原因")
        replaceEntry(entry.copy(status = STATUS_SKIPPED, skipReason = reason))
        mutations.add(
            DoseMutation(
                type = DoseMutationType.MARK_SKIPPED,
                itemId = itemId,
                doseNo = entry.doseNo,
                groupKey = groupKey,
                actorUserId = actorUserId,
                now = now,
                fromStatus = STATUS_PENDING,
                vaccinatedOn = null,
                place = null,
                note = null,
                skipReason = reason,
                plannedOn = null,
                offsetDays = 0,
                deltaDays = 0,
            ),
        )
        events.add(VaccinationDoseSkipped(now, familyId, childId, itemId, entry.doseNo))
    }

    /** 取消不接种（`skipped → pending`）：同组后面不能有已接种的剂次。 */
    fun unskip(itemId: Long, actorUserId: Long, now: Long) {
        val entry = requireEntry(itemId)
        if (entry.status != STATUS_SKIPPED) {
            throw DomainException.validation(1054, "这一剂没有被标记为不接种")
        }
        requireNothingDoneAfter(entry)
        replaceEntry(entry.copy(status = STATUS_PENDING, skipReason = null))
        mutations.add(
            DoseMutation(
                type = DoseMutationType.UNSKIP,
                itemId = itemId,
                doseNo = entry.doseNo,
                groupKey = groupKey,
                actorUserId = actorUserId,
                now = now,
                fromStatus = STATUS_SKIPPED,
                vaccinatedOn = null,
                place = null,
                note = null,
                skipReason = null,
                plannedOn = null,
                offsetDays = 0,
                deltaDays = 0,
            ),
        )
        events.add(VaccinationDoseUnskipped(now, familyId, childId, itemId, entry.doseNo))
    }

    /**
     * 改本剂计划日，并按相同天数顺延同组后续未接种剂次。
     *
     * <p>平移量 = `新计划日 − 当前计划日`（不是把后续都设成新日期）。本剂自己与后续剂次
     * 走同一套"绝对日期 / 偏移量"规则：`planned_on` 非空的挪绝对日期，为空的挪 `offset_days`；
     * 原来"未安排"（无计划日）的本剂直接定下新日期，不推后续；`diff=0` 不写库。
     */
    fun reschedule(
        itemId: Long,
        plannedOn: String?,
        shiftFollowing: Boolean,
        actorUserId: Long,
        today: CivilDay,
        now: Long,
    ): RescheduleOutcome {
        val entry = requireEntry(itemId)
        if (entry.status != STATUS_PENDING) {
            throw DomainException.validation(1054, "只有未接种的剂次可以调整计划日期")
        }
        if (plannedOn == null || plannedOn.isBlank()) {
            throw DomainException.validation(1047, "调整计划日期时，计划日期不能为空")
        }
        val newDay = VaccinePlanCalculator.requirePlanDay(plannedOn, birthday, today)
        val current = entry.plannedDay(birthday)
        if (current == null) {
            // 原来未安排：直接定下来，没有差值可算，也没有后续可推
            replaceEntry(entry.copy(plannedOn = newDay.iso(), offsetDays = 0))
            mutations.add(updatePlanMutation(entry, newDay.iso(), 0, actorUserId, now))
            events.add(VaccinationDoseRescheduled(now, familyId, childId, itemId, entry.doseNo, 0, 0))
            return RescheduleOutcome(0, emptyList())
        }
        val diff = current.daysUntil(newDay)
        if (diff == 0) {
            return RescheduleOutcome(0, emptyList())
        }
        applyDelta(entry, diff, actorUserId, now)

        val shifted = mutableListOf<ShiftedDose>()
        if (shiftFollowing) {
            for (follower in entries.toList()) {
                if (follower.itemId in removedItemIds) continue
                if (follower.doseNo <= entry.doseNo || follower.status != STATUS_PENDING) continue
                val planned = follower.plannedDay(birthday) ?: continue
                applyDelta(follower, diff, actorUserId, now)
                shifted.add(ShiftedDose(follower.itemId, planned.plusDays(diff).iso()))
            }
        }
        events.add(
            VaccinationDoseRescheduled(now, familyId, childId, itemId, entry.doseNo, diff, shifted.size),
        )
        return RescheduleOutcome(diff, shifted)
    }

    // ------------------------------------------------------------------ 移除

    /**
     * 单条移除：`auto` 来源永不可单删（会留下剂次空洞）；已接种 / 后面已有已接种的也不可移除。
     */
    fun removeDose(itemId: Long, actorUserId: Long, now: Long): RemovalOutcome {
        val entry = requireEntry(itemId)
        if (entry.source == "auto") {
            throw DomainException.validation(1054, "免疫规划疫苗不能单条移除，可以整组移除或标记为不接种")
        }
        if (entry.status == STATUS_DONE) {
            throw DomainException.validation(1054, "这一剂已接种，请先撤销接种记录")
        }
        val doneAfter = entries.any {
            it.itemId !in removedItemIds && it.doseNo > entry.doseNo && it.status == STATUS_DONE
        }
        if (doneAfter) {
            throw DomainException.validation(1054, "后续剂次已接种，不能移除这一剂")
        }
        removedItemIds.add(itemId)
        mutations.add(
            DoseMutation(
                type = DoseMutationType.SOFT_DELETE,
                itemId = itemId,
                doseNo = entry.doseNo,
                groupKey = groupKey,
                actorUserId = actorUserId,
                now = now,
                fromStatus = entry.status,
                vaccinatedOn = null,
                place = null,
                note = null,
                skipReason = null,
                plannedOn = null,
                offsetDays = 0,
                deltaDays = 0,
            ),
        )
        events.add(VaccinationDoseRemoved(now, familyId, childId, itemId, entry.doseNo))
        return RemovalOutcome(1, listOf(entry.doseNo), 0)
    }

    /**
     * 整组移除：组内有任何已接种就拒（1059 点名最小剂次）；否则整组软删。
     */
    fun removeGroup(actorUserId: Long, now: Long): RemovalOutcome {
        val alive = entries.filter { it.itemId !in removedItemIds }
        if (alive.isEmpty()) {
            throw DomainException.notFound(4011, "这一组不存在或已被移除")
        }
        val done = alive.filter { it.status == STATUS_DONE }.minByOrNull { it.doseNo }
        if (done != null) {
            throw DomainException.validation(
                1059,
                "这组里有已接种的剂次（第 ${done.doseNo} 剂），请先撤销接种记录",
            )
        }
        removedItemIds.addAll(alive.map { it.itemId })
        val doseNos = alive.map { it.doseNo }.sorted()
        val deleted = alive.size
        mutations.add(
            DoseMutation(
                type = DoseMutationType.SOFT_DELETE_GROUP,
                itemId = 0L,
                doseNo = 0,
                groupKey = groupKey,
                actorUserId = actorUserId,
                now = now,
                fromStatus = null,
                vaccinatedOn = null,
                place = null,
                note = null,
                skipReason = null,
                plannedOn = null,
                offsetDays = 0,
                deltaDays = 0,
            ),
        )
        events.add(VaccinationGroupRemoved(now, familyId, childId, groupKey, deleted))
        return RemovalOutcome(deleted, doseNos, alive.count { it.status == STATUS_SKIPPED })
    }

    // ------------------------------------------------------------------ 内部

    private fun requireEntry(itemId: Long): VaccineDoseEntry =
        entries.firstOrNull { it.itemId == itemId && it.itemId !in removedItemIds }
            ?: throw DomainException.notFound(4011, "接种计划项不存在或已被移除")

    private fun replaceEntry(updated: VaccineDoseEntry) {
        val index = entries.indexOfFirst { it.itemId == updated.itemId }
        if (index >= 0) {
            entries[index] = updated
        }
    }

    private fun doseStates(): List<VaccinationDose> =
        entries.filter { it.itemId !in removedItemIds }.map { VaccinationDose(it.doseNo, it.status) }

    private fun requirePrefixClear(entry: VaccineDoseEntry) {
        val gap = VaccinationOrderPolicy.firstGap(doseStates(), entry.doseNo) ?: return
        val gapEntry = entryByDoseNo(gap.doseNo)
            ?: throw IllegalStateException("顺序约束指出的剂次不在同组行里：${gap.doseNo}")
        throw DomainException.validation(
            1057,
            "请先记录第 ${gapEntry.doseNo} 剂的接种情况",
            VaccinationOrderBlock(VaccinationGapInfo(gapEntry.itemId, gapEntry.doseNo, gapEntry.title)),
        )
    }

    private fun requireNothingDoneAfter(entry: VaccineDoseEntry) {
        val later = VaccinationOrderPolicy.doneAfter(doseStates(), entry.doseNo) ?: return
        val laterEntry = entryByDoseNo(later.doseNo)
            ?: throw IllegalStateException("顺序约束指出的剂次不在同组行里：${later.doseNo}")
        throw DomainException.validation(
            1057,
            "请先撤销第 ${laterEntry.doseNo} 剂的接种记录",
            VaccinationOrderBlock(VaccinationGapInfo(laterEntry.itemId, laterEntry.doseNo, laterEntry.title)),
        )
    }

    /**
     * 把某一剂的计划日挪 `diff` 天：绝对日期行改 `planned_on`（保留原偏移列），偏移行只加偏移量。
     * 坏日期（解析不出）按"未安排"处理：不动它，也不编一个日期。
     */
    private fun applyDelta(entry: VaccineDoseEntry, diff: Int, actorUserId: Long, now: Long) {
        if (entry.plannedOn != null) {
            val current = CivilDay.parse(entry.plannedOn) ?: return
            val next = current.plusDays(diff).iso()
            replaceEntry(entry.copy(plannedOn = next))
            mutations.add(updatePlanMutation(entry, next, entry.offsetDays, actorUserId, now))
        } else {
            replaceEntry(entry.copy(offsetDays = entry.offsetDays + diff))
            mutations.add(
                DoseMutation(
                    type = DoseMutationType.SHIFT_OFFSET,
                    itemId = entry.itemId,
                    doseNo = entry.doseNo,
                    groupKey = groupKey,
                    actorUserId = actorUserId,
                    now = now,
                    fromStatus = STATUS_PENDING,
                    vaccinatedOn = null,
                    place = null,
                    note = null,
                    skipReason = null,
                    plannedOn = null,
                    offsetDays = 0,
                    deltaDays = diff,
                ),
            )
        }
    }

    private fun updatePlanMutation(
        entry: VaccineDoseEntry,
        plannedOn: String,
        offsetDays: Int,
        actorUserId: Long,
        now: Long,
    ): DoseMutation = DoseMutation(
        type = DoseMutationType.UPDATE_PLAN,
        itemId = entry.itemId,
        doseNo = entry.doseNo,
        groupKey = groupKey,
        actorUserId = actorUserId,
        now = now,
        fromStatus = STATUS_PENDING,
        vaccinatedOn = null,
        place = null,
        note = null,
        skipReason = null,
        plannedOn = plannedOn,
        offsetDays = offsetDays,
        deltaDays = 0,
    )
}
