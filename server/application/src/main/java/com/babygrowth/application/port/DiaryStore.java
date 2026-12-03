package com.babygrowth.application.port;

import com.babygrowth.application.model.Views.DiaryCard;
import com.babygrowth.application.model.Views.DiaryRow;
import com.babygrowth.application.model.Views.DeletedDiaryRow;
import java.util.List;
import java.util.Optional;

/** 内容域出站端口。本期只有日记，评论/点赞表已建但代码在下一轮补。 */
public interface DiaryStore {

    /**
     * 写入日记，返回主键。审核状态由调用方决定（先写 {@code auditing}，审核回来再改）。
     *
     * @param familyId 必须由 {@code child.family_id} 推导，不能信前端传的值
     */
    long createDiary(long familyId, long childId, long authorMemberId, long authorUserId,
                     String title, String textContent, int imageCount, long postTime,
                     String auditStatus, long now);

    /**
     * 时间轴游标分页。
     *
     * <p>用 {@code (post_time, id)} 而不是 OFFSET：补录会插队，OFFSET 必然重复或漏记录。
     * {@code cursorTime}/{@code cursorId} 为 null 表示第一页。
     *
     * <p>可见性：{@code audit_status='pass'} 或作者本人（审核中的帖子自己能看到）。
     */
    List<DiaryCard> pageTimeline(long childId, long viewerUserId,
                                 Long cursorTime, Long cursorId, int limit);

    /**
     * 查一条日记（详情、编辑、删除共用）。
     *
     * <p><b>可见性写在 SQL 里</b>（{@code audit_status='pass' OR 作者本人}），与时间轴同一条条件：
     * 查不到就返回空，调用方统一按 404 处理。这样"列表看不到但能靠 id 猜到"的洞不存在，
     * 也不会出现两处条件写反。
     */
    Optional<DiaryRow> findRow(long familyId, long diaryId, long viewerUserId);

    /**
     * 改内容（标题 + 正文），并把审核状态打回 {@code auditing}。
     *
     * <p>CAS：{@code deleted_seq=0 AND status='normal'}，返回 false 表示这条已被删/被隐藏，
     * 调用方按 404 处理，不要盲目覆盖。
     */
    boolean updateContent(long familyId, long diaryId, String title, String textContent,
                          String auditStatus, long now);

    /**
     * 回填审核结果。CAS 在 {@code audit_status='auditing'} 上：并发编辑把状态打回 auditing 后，
     * 迟到的旧结果不会覆盖新一轮。
     */
    boolean markAudit(long diaryId, String auditStatus, String rejectReason, long now);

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
