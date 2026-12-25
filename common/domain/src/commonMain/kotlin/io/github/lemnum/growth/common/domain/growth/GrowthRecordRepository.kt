package io.github.lemnum.growth.common.domain.growth

/**
 * 生长记录仓储（领域端口）。
 *
 * <p>读路径（列表 / 曲线 / 月龄计算）继续走 `GrowthStore` 视图查询；本端口只服务写路径。
 * "同一天一条"由唯一索引保证：仓储把唯一键冲突翻译成 5017，把 CAS 影响 0 行翻译成 4006。
 */
interface GrowthRecordRepository {

    /** 新增一条，返回记录 id；同一天已有记录抛 5017。 */
    fun create(familyId: Long, childId: Long, record: GrowthRecord, actorUserId: Long, now: Long): Long

    /** 整包替换某一条；改到已有日期抛 5017，记录已删抛 4006。 */
    fun update(familyId: Long, childId: Long, recordId: Long, record: GrowthRecord, now: Long)

    /** 删除某一条；已删或不存在抛 4006。 */
    fun softDelete(familyId: Long, childId: Long, recordId: Long, actorUserId: Long, now: Long)
}
