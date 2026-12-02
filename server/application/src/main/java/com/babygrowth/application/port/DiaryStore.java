package com.babygrowth.application.port;

import com.babygrowth.application.model.Views.DiaryCard;
import com.babygrowth.application.model.Views.DiaryRow;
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
     */
    boolean softDelete(long familyId, long diaryId, long deletedByUserId, long now);
}
