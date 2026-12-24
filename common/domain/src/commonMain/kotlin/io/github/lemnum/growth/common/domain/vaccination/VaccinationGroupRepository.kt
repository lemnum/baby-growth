package io.github.lemnum.growth.common.domain.vaccination

import io.github.lemnum.growth.common.domain.shared.CivilDay

/**
 * 接种组聚合的仓储（写路径）。
 *
 * <p>聚合按 `group_key` 加载与保存：状态迁移的 CAS 落在仓储实现里（每次写 UPDATE 都以
 * 加载时的状态为条件，影响 0 行抛 `409/5022`）。读路径（时间轴 / 目录 / 详情）继续走
 * 应用层的只读投影端口，不为读页加载聚合。
 */
interface VaccinationGroupRepository {

    /**
     * 加载同组全部未删剂次；没有行时返回 null。
     *
     * @param birthday 宝宝生日（用于把"偏移量模式"的剂次换算成计划日；不落库）
     */
    fun findGroup(familyId: Long, childId: Long, groupKey: String, birthday: CivilDay?): VaccinationGroup?

    /** 按某一剂的行号加载它所在的整组；行不存在或已删返回 null。 */
    fun findGroupOfItem(familyId: Long, childId: Long, itemId: Long, birthday: CivilDay?): VaccinationGroup?

    /** 把聚合上挂起的写指令按顺序落库；任一步 CAS 失败抛领域异常并回滚。 */
    fun save(group: VaccinationGroup)
}
