package io.github.lemnum.growth.infrastructure.persistence.mapper;

import io.github.lemnum.growth.application.model.Views.DeletedDiaryRow;
import io.github.lemnum.growth.application.model.Views.DiaryCalendarDay;
import io.github.lemnum.growth.application.model.Views.DiaryCard;
import io.github.lemnum.growth.application.model.Views.DiaryRow;
import io.github.lemnum.growth.infrastructure.persistence.entity.Diary;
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
                                 @Param("fromMillis") Long fromMillis,
                                 @Param("toMillis") Long toMillis,
                                 @Param("cursorTime") Long cursorTime,
                                 @Param("cursorId") Long cursorId,
                                 @Param("limit") int limit);

    /**
     * 关键词搜索：标题或正文包含关键词（{@code pattern} 已由用例层转义并加好 {@code %...%}）。
     *
     * <p>与 {@link #pageTimeline} 同一可见性、同一排序、同一游标，只是多一个匹配条件。
     * 中文按字面匹配（SQLite LIKE 只对 ASCII 大小写不敏感），当前量级全扫足够；
     * 到十万条再考虑 FTS5。
     */
    List<DiaryCard> searchTimeline(@Param("childId") long childId,
                                   @Param("viewerUserId") long viewerUserId,
                                   @Param("pattern") String pattern,
                                   @Param("cursorTime") Long cursorTime,
                                   @Param("cursorId") Long cursorId,
                                   @Param("limit") int limit);

    /**
     * 归档日历：只返回有记录的日子，按本地日倒序。
     *
     * <p>日期的"本地"换算用 {@code tzOffsetMinutes}，与分页边界必须同源（见 DiaryPeriods）。
     * 可见性与时间轴逐字一致。
     */
    List<DiaryCalendarDay> calendar(@Param("childId") long childId,
                                    @Param("viewerUserId") long viewerUserId,
                                    @Param("tzOffsetMinutes") int tzOffsetMinutes);

    /**
     * 往年同月日的记录（"历史上的今天"）。
     *
     * @param monthDay   本地 {@code MM-dd}
     * @param todayStart 本地今天 00:00 的毫秒：严格小于它才算"往年"，今天的记录不重复出现
     */
    List<DiaryCard> onThisDay(@Param("childId") long childId,
                              @Param("viewerUserId") long viewerUserId,
                              @Param("monthDay") String monthDay,
                              @Param("todayStart") long todayStart,
                              @Param("tzOffsetMinutes") int tzOffsetMinutes,
                              @Param("limit") int limit);

    /**
     * 同月同日的其他日记（排除锚点 {@code excludeDiaryId} 本身）。
     * 可见性 / 排序 / 上限与 {@link #onThisDay} 逐字一致，避免"那年今日"与详情入口两套口径。
     */
    List<DiaryCard> sameDay(@Param("childId") long childId,
                            @Param("viewerUserId") long viewerUserId,
                            @Param("monthDay") String monthDay,
                            @Param("todayStart") long todayStart,
                            @Param("excludeDiaryId") long excludeDiaryId,
                            @Param("tzOffsetMinutes") int tzOffsetMinutes,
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
     * 改内容，并把需要重审的段打回 {@code auditing}。
     *
     * <p>分段状态由用例层决定后传进来：内容没变的段保留原结论（不重复花钱审一遍），
     * 空的段直接 {@code pass}。{@code audit_status} 由 SQL 按三段 + 图片聚合重算，
     * 不由调用方传——聚合规则只能有一份。
     *
     * <p>{@code postTime} 是传进来的<b>最终值</b>（不改就是原值）：这里不做"空则沿用"
     * 的判断，那种判断放 SQL 里会让"没传"和"传了 0"各有各的语义，说不清。
     *
     * <p>{@code clearManualAudit} 为 false 时人工审核结论四列原样保留（SQL 用 CASE 而不是
     * 两条 UPDATE，保证"内容变 / 人工结论清"原子发生）。
     *
     * @return 影响行数；0 表示日记已被删/被隐藏/不属于该家庭
     */
    int updateContent(@Param("familyId") long familyId,
                      @Param("diaryId") long diaryId,
                      @Param("title") String title,
                      @Param("textContent") String textContent,
                      @Param("postTime") long postTime,
                      @Param("locationName") String locationName,
                      @Param("locationAddress") String locationAddress,
                      @Param("locationLat") Double locationLat,
                      @Param("locationLng") Double locationLng,
                      @Param("titleAuditStatus") String titleAuditStatus,
                      @Param("titleAuditReason") String titleAuditReason,
                      @Param("textAuditStatus") String textAuditStatus,
                      @Param("textAuditReason") String textAuditReason,
                      @Param("clearManualAudit") boolean clearManualAudit,
                      @Param("now") long now);

    /**
     * 同步 {@code image_count}（编辑换图后调用）。
     *
     * <p>单独一条 UPDATE 而不是塞进 {@link #updateContent}：换图时图片行是在
     * {@code updateContent} 之后才重写的，两件事挤在一条 SQL 里只会让"改文字"这条路径
     * 也背上那个参数。
     */
    int updateImageCount(@Param("diaryId") long diaryId,
                         @Param("imageCount") int imageCount,
                         @Param("now") long now);

    /**
     * 回填标题的审核结论，并重算聚合状态。
     *
     * <p>CAS 在 {@code title_audit_status='auditing'} 上：迟到的旧结果不能覆盖新一轮编辑触发的审核。
     */
    int markTitleAudit(@Param("diaryId") long diaryId,
                       @Param("status") String status,
                       @Param("reason") String reason,
                       @Param("now") long now);

    /** 回填正文的审核结论，规则同 {@link #markTitleAudit}。 */
    int markTextAudit(@Param("diaryId") long diaryId,
                      @Param("status") String status,
                      @Param("reason") String reason,
                      @Param("now") long now);

    /**
     * 只重算聚合状态（图片审核结论变化后调用）。
     *
     * <p>图片的状态存在 {@code file_asset} 上，改一张图不需要重写标题/正文的结论，
     * 但 {@code diary.audit_status} 必须跟着变——它是可见性的唯一依据。
     */
    int refreshAudit(@Param("diaryId") long diaryId, @Param("now") long now);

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
