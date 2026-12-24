package io.github.lemnum.growth.common.domain.diary

/**
 * 日记聚合的仓储（写路径）。
 *
 * <p>只负责"日记自身"这一行的创建、内容保存、软删与恢复的 CAS 写；
 * 关联宝宝、图片绑定、回收站冻结等跨端口动作留在用例层同一事务里（仓储不越界）。
 * 读路径（时间轴 / 搜索 / 日历 / 回收站列表 / 详情）继续走应用层的只读投影端口。
 */
interface DiaryRepository {

    /** 新建日记及其关联宝宝，返回日记主键（审核初态与分段状态取自聚合）。 */
    fun create(familyId: Long, childIds: List<Long>, authorMemberId: Long, authorUserId: Long,
               diary: Diary, now: Long): Long

    /**
     * 保存编辑结果（内容 + 业务时间 + 地点 + 分段状态 + 人工结论清空），CAS 在
     * `deleted_seq=0 AND status='normal'` 上。返回 false 表示这条已被删/被隐藏，调用方按 404 处理。
     */
    fun saveEdit(familyId: Long, diary: Diary, decision: DiaryEditDecision, now: Long): Boolean

    /** 软删进入回收站：`deleted_seq=id`，CAS 在 `deleted_seq=0` 上；false = 并发已删。 */
    fun softDelete(familyId: Long, diaryId: Long, deletedByUserId: Long, purgeAt: Long, now: Long): Boolean

    /** 恢复：CAS 在 `deleted_seq=原值` 且 `purge_at > now`；false = 已被恢复或刚过期（5004）。 */
    fun restore(familyId: Long, diaryId: Long, deletedSeq: Long, now: Long): Boolean
}
