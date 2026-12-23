package io.github.lemnum.growth.application.port;

import io.github.lemnum.growth.application.model.Views.DiaryCalendarDay;
import io.github.lemnum.growth.application.model.Views.DiaryCard;
import io.github.lemnum.growth.application.model.Views.DiaryChildRef;
import io.github.lemnum.growth.application.model.Views.DiaryRow;
import io.github.lemnum.growth.application.model.Views.DeletedDiaryRow;
import java.util.List;
import java.util.Optional;

/** 内容域出站端口。本期只有日记，评论/点赞表已建但代码在下一轮补。 */
public interface DiaryStore {

    /**
     * 写入日记及其关联宝宝（{@code diary} + N 条 {@code diary_child}），返回日记主键。
     * 审核状态由调用方决定（先写 {@code auditing}，审核回来再改）。
     *
     * <p>标题与正文的分段状态一起写：内容为空的段直接 {@code pass}——
     * 没写东西就没有"没过"这回事，留着 auditing 会让整条日记永远卡在待审。
     *
     * @param familyId 必须由 {@code child.family_id} 推导，不能信前端传的值
     * @param childIds 关联宝宝（至少 1 个，已去重、已校验属于该家庭）；第一个是主归属
     */
    long createDiary(long familyId, List<Long> childIds, long authorMemberId, long authorUserId,
                     String title, String textContent, int imageCount, long postTime,
                     String locationName, String locationAddress,
                     Double locationLat, Double locationLng,
                     String auditStatus, String titleAuditStatus, String textAuditStatus, long now);

    /** 日记当前关联的宝宝（主归属排第一，其余按家庭宝宝顺序）。 */
    List<DiaryChildRef> listChildren(long diaryId);

    /** 这条日记是否关联了某个宝宝（时间轴外的锚点校验用）。 */
    boolean isLinked(long diaryId, long childId);

    /**
     * 整包替换关联宝宝：{@code childIds} 第一个成为新主归属，同步
     * {@code diary.child_id} 与 {@code diary_child}（被移除的解除关联、新增的写入）。
     *
     * <p>必须在调用方事务里，与内容更新一起成功或一起回滚。
     */
    void replaceChildren(long familyId, long diaryId, List<Long> childIds, long now);

    /**
     * 时间轴游标分页。
     *
     * <p>用 {@code (post_time, id)} 而不是 OFFSET：补录会插队，OFFSET 必然重复或漏记录。
     * {@code cursorTime}/{@code cursorId} 为 null 表示第一页。
     *
     * <p>{@code fromMillis}/{@code toMillis} 是可选的时间区间（{@code [from, to)}），
     * 用于"只看某个月 / 某一天"；区间由用例层按本地时区算好，端口不碰时区。
     *
     * <p>可见性：{@code audit_status='pass'} 或作者本人（审核中的帖子自己能看到）。
     */
    List<DiaryCard> pageTimeline(long childId, long viewerUserId,
                                 Long fromMillis, Long toMillis,
                                 Long cursorTime, Long cursorId, int limit);

    /**
     * 关键词搜索：标题或正文包含关键词，可见性/排序/游标与时间轴一致。
     *
     * @param pattern 已转义 {@code % _ \} 并包好 {@code %...%} 的 LIKE 模式
     */
    List<DiaryCard> searchTimeline(long childId, long viewerUserId, String pattern,
                                   Long cursorTime, Long cursorId, int limit);

    /**
     * 归档日历：有记录的本地日 + 准确条数，倒序。
     *
     * <p>可见性与时间轴逐字一致，否则"索引 8 条、点进去 5 条"。
     */
    List<DiaryCalendarDay> calendar(long childId, long viewerUserId, int tzOffsetMinutes);

    /**
     * 同月日的记录（历史上的今天）。
     *
     * @param monthDay   本地 {@code MM-dd}
     * @param todayStart 本地今天 00:00 的毫秒，{@code post_time < todayStart} 才算往年
     * @param excludeDiaryId 可空：非空时排除这条日记自己（详情页「历史上的这一天」的锚点）
     */
    List<DiaryCard> onThisDay(long childId, long viewerUserId, String monthDay,
                              long todayStart, Long excludeDiaryId,
                              int tzOffsetMinutes, int limit);

    /**
     * 查一条日记（详情、编辑、删除共用）。
     *
     * <p><b>可见性写在 SQL 里</b>（{@code audit_status='pass' OR 作者本人}），与时间轴同一条条件：
     * 查不到就返回空，调用方统一按 404 处理。这样"列表看不到但能靠 id 猜到"的洞不存在，
     * 也不会出现两处条件写反。
     */
    Optional<DiaryRow> findRow(long familyId, long diaryId, long viewerUserId,
                               Long viewChildId);

    /** 主归属口径（不指定查看宝宝）；行动/编辑/删除等不涉及称谓的路径用这条。 */
    default Optional<DiaryRow> findRow(long familyId, long diaryId, long viewerUserId) {
        return findRow(familyId, diaryId, viewerUserId, null);
    }

    /**
     * 改内容（标题 + 正文 + 业务时间），并把需要重审的段打回 {@code auditing}。
     *
     * <p>哪一段要重审由用例层判断后传进来：内容没变的段保留原结论，不为一句没改的话再付一次审核费。
     *
     * <p>{@code postTime} 是<b>最终值</b>（用户没改日期就传原值）：这条记录挂在时间轴的哪一天，
     * 由它决定，与 {@code created_at}（落库时刻）无关。改了它会挪段，这是预期。
     *
     * <p>地点四列也是<b>最终值</b>：编辑是整包替换，不传地点（全 null）就是把地点清掉；
     * 四列同时为 null 表示这条记录不标地点。
     *
     * <p>{@code clearManualAudit} 决定是否在同一条 UPDATE 里把人工审核结论清回 {@code none}：
     * 只在真正引入新内容（文本改动 / 新增图片）时为 true；纯调图片顺序、删图、改时间地点时
     * 必须为 false，否则已人工通过的记录会因未改变的驳回图片重新变成未通过。
     *
     * <p>CAS：{@code deleted_seq=0 AND status='normal'}，返回 false 表示这条已被删/被隐藏，
     * 调用方按 404 处理，不要盲目覆盖。
     */
    boolean updateContent(long familyId, long diaryId, String title, String textContent,
                          long postTime,
                          String locationName, String locationAddress,
                          Double locationLat, Double locationLng,
                          String titleAuditStatus, String titleAuditReason,
                          String textAuditStatus, String textAuditReason,
                          boolean clearManualAudit, long now);

    /**
     * 同步图片张数（编辑换图后调用）。
     *
     * <p>{@code image_count} 是列表页铺图位的唯一依据：它和 {@code diary_image} 行数差一张，
     * 前端就会在详情页留一个永远没有内容的灰格，而没有任何接口能修。
     */
    void updateImageCount(long diaryId, int imageCount, long now);

    /**
     * 回填标题的审核结论并重算聚合状态。CAS 在 {@code title_audit_status='auditing'} 上：
     * 并发编辑把它打回 auditing 后，迟到的旧结果不会覆盖新一轮。
     *
     * @return false 表示这一轮结果已过期（被新一轮编辑抢先），调用方忽略即可
     */
    boolean markTitleAudit(long diaryId, String status, String reason, long now);

    /** 回填正文的审核结论，规则同 {@link #markTitleAudit}。 */
    boolean markTextAudit(long diaryId, String status, String reason, long now);

    /** 只重算聚合状态（图片审核结论变化后调用）。 */
    void refreshAudit(long diaryId, long now);

    /**
     * 逻辑删除：{@code deleted_seq = id}（不是 1），配合唯一索引让同一行可反复插入。
     * CAS 在 {@code deleted_seq=0} 上，重复删返回 false。
     *
     * @param purgeAt 回收站到期时刻，<b>删除那一刻算好的快照</b>。不能查询时现算：
     *                管理员把保留期从 30 天改成 7 天，不能让已在回收站里的记录瞬间不可恢复
     */
    boolean softDelete(long familyId, long diaryId, long deletedByUserId, long purgeAt, long now);

    /**
     * 最近删除（回收站）分页。
     *
     * <p>只返回**还没到期**的（{@code purge_at > now}）：过期的记录既恢复不了，
     * 留在列表里就只是一个点了报错的死按钮。
     *
     * <p>可见范围：{@code includeAll} 为 true（家庭创建者）看全部；否则只看
     * "我写的"与"我删的"。给别人看"你无权恢复的记录"没有意义，而"谁删了什么"本身
     * 也不该在家庭成员之间随便公开。
     */
    List<DeletedDiaryRow> pageDeleted(long familyId, long viewerUserId, boolean includeAll,
                                      Long cursorDeletedAt, Long cursorId, int limit, long now);

    /**
     * 按 id 查一条**已删除**的日记（恢复入口）。查不到返回空——包括"没删"的情况，
     * 用例层统一按 404 处理：对着一张没删的记录点恢复，说明前端的列表是旧数据。
     */
    Optional<DeletedDiaryRow> findDeletedRow(long familyId, long diaryId);

    /**
     * 恢复：{@code deleted_seq} 由调用方给出（从 {@link #findDeletedRow} 拿到），CAS 在它上面。
     *
     * <p>两个条件缺一不可：{@code deleted_seq = 原值} 挡住"两个请求同时恢复"，
     * {@code purge_at > now} 挡住"列表是 30 天前打开的、点的时候已经过期"。
     *
     * @return false 表示这条已被别人恢复、或刚刚过期
     */
    boolean restore(long familyId, long diaryId, long deletedSeq, long now);

    /**
     * 把整个家庭的回收站**立即到期**（清空回收站）。
     *
     * <p>不在这里删盘：{@code purge_at = now} 之后这些记录立刻从列表消失、也恢复不了，
     * 物理文件交给既有的清理任务（它已经在做 CAS → 删盘 → 失败退回那一套）。
     * 一次点击删掉几百张图不该占着请求线程——那正是"顺手做点好事"变成超时的经典场景。
     *
     * @return 受影响的日记条数
     */
    int expireAllDeleted(long familyId, long now);
}
