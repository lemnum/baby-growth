package com.babygrowth.infrastructure.persistence.mapper;

import com.babygrowth.application.model.Views.DeletedDiaryRow;
import com.babygrowth.application.model.Views.DiaryCard;
import com.babygrowth.application.model.Views.DiaryRow;
import com.babygrowth.infrastructure.persistence.entity.Diary;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import java.util.List;
import org.apache.ibatis.annotations.Param;

/** {@code diary} Mapper。 */
public interface DiaryMapper extends BaseMapper<Diary> {

    /**
     * 时间轴游标分页：{@code (post_time, id) < (cursorTime, cursorId)}，按 {@code post_time DESC, id DESC}。
     *
     * <p>不用 OFFSET：补录会插队，OFFSET 必然重复或漏记录。依赖
     * {@code ix_diary_timeline(child_id, post_time DESC, id DESC) WHERE deleted_seq = 0}。
     *
     * <p>可见性：审核通过的，或作者本人（审核中的自己能看到）。家人看不到未过审的内容。
     */
    List<DiaryCard> pageTimeline(@Param("childId") long childId,
                                 @Param("viewerUserId") long viewerUserId,
                                 @Param("cursorTime") Long cursorTime,
                                 @Param("cursorId") Long cursorId,
                                 @Param("limit") int limit);

    /**
     * 单条查全（宝宝名 + 作者名）。
     *
     * <p>可见性条件与 {@link #pageTimeline} 逐字一致，别在这里"顺手放宽"：
     * 两处条件一旦不同，就会出现"列表看不到、详情能看到"的越权。
     */
    DiaryRow findRow(@Param("familyId") long familyId,
                     @Param("diaryId") long diaryId,
                     @Param("viewerUserId") long viewerUserId);

    /**
     * 改内容并打回审核。
     *
     * @return 影响行数；0 表示日记已被删/被隐藏/不属于该家庭
     */
    int updateContent(@Param("familyId") long familyId,
                      @Param("diaryId") long diaryId,
                      @Param("title") String title,
                      @Param("textContent") String textContent,
                      @Param("auditStatus") String auditStatus,
                      @Param("now") long now);

    /** 回填审核结果（CAS 在 {@code audit_status='auditing'}）。 */
    int markAudit(@Param("diaryId") long diaryId,
                  @Param("auditStatus") String auditStatus,
                  @Param("rejectReason") String rejectReason,
                  @Param("now") long now);

    /**
     * 逻辑删除：{@code deleted_seq = id}，同时写入回收站到期时刻。
     *
     * <p>{@code purgeAt} 是删除那一刻算好的快照：查询时用 {@code deleted_at + 当前配置} 现算，
     * 会让管理员一改配置就把一批记录变成不可恢复（与 family.purge_available_at 同一条规则）。
     */
    int softDelete(@Param("familyId") long familyId,
                   @Param("diaryId") long diaryId,
                   @Param("deletedBy") long deletedBy,
                   @Param("purgeAt") long purgeAt,
                   @Param("now") long now);

    /**
     * 最近删除列表：{@code deleted_seq <> 0 AND purge_at > now}，按删除时间倒序。
     *
     * <p>走 {@code ix_diary_deleted(family_id, deleted_at DESC) WHERE deleted_seq <> 0}；
     * {@code purge_at > now} 是索引之后的行级过滤，家庭量级下不值得再加一个部分索引。
     *
     * <p>{@code includeAll=false} 时只看"我写的"和"我删的"。
     */
    List<DeletedDiaryRow> pageDeleted(@Param("familyId") long familyId,
                                      @Param("viewerUserId") long viewerUserId,
                                      @Param("includeAll") boolean includeAll,
                                      @Param("cursorDeletedAt") Long cursorDeletedAt,
                                      @Param("cursorId") Long cursorId,
                                      @Param("limit") int limit,
                                      @Param("now") long now);

    /** 按 id 查一条已删除的日记（恢复入口）。不带可见性条件——删的时候已经判过权限了。 */
    DeletedDiaryRow findDeletedRow(@Param("familyId") long familyId,
                                   @Param("diaryId") long diaryId);

    /** 恢复：CAS 在 {@code deleted_seq} 与 {@code purge_at > now} 上。 */
    int restore(@Param("familyId") long familyId,
                @Param("diaryId") long diaryId,
                @Param("deletedSeq") long deletedSeq,
                @Param("now") long now);

    /**
     * 清空回收站：把全家庭已删除的日记的 {@code purge_at} 拉到此刻。
     *
     * <p>只改到期时刻，不删行、不删盘：记录立刻从列表消失且不可恢复，
     * 文件由既有的清理任务按 {@code purge_at <= now} 选中后删盘。
     */
    int expireAllDeleted(@Param("familyId") long familyId, @Param("now") long now);

    // ------------------------------------------------------------------ 互动计数

    /**
     * 点赞数 +1。<b>只能由 {@code INSERT OR IGNORE} 返回 1 时调用</b>，两者在同一事务内。
     *
     * <p>不做 {@code like_count = (SELECT COUNT(*))} 的重算式：点赞量级小（一个家庭 ≤20 人），
     * 重算虽然绝对正确，但每次点赞都要多扫一遍索引；而 +1 只要放进事务，
     * 崩溃与并发都不会造成漂移——真正的风险是"忘了放进事务"，那由调用方保证。
     */
    int incrementLikeCount(@Param("diaryId") long diaryId);

    /**
     * 点赞数 -1，用 {@code MAX(like_count - 1, 0)} 兜底。
     *
     * <p>03 §3 明确"不容忍 &lt;0"：历史数据若因为早期 bug 漂移过，负号会一路显示给用户，
     * 而裸露的 {@code like_count - 1} 会让这个错误从第一屏一直传到删除家庭。
     */
    int decrementLikeCount(@Param("diaryId") long diaryId);

    int incrementCommentCount(@Param("diaryId") long diaryId);

    int decrementCommentCount(@Param("diaryId") long diaryId);

    /**
     * 单读点赞数。
     *
     * <p>写操作结束后要回权威值给前端（本地先变的那份可能算错），
     * 但不该为了一个整数再走一次带可见性 JOIN 的 {@code findRow}。
     */
    Integer selectLikeCount(@Param("diaryId") long diaryId);

    Integer selectCommentCount(@Param("diaryId") long diaryId);
}
