package com.babygrowth.infrastructure.persistence.mapper;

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

    /** 逻辑删除：{@code deleted_seq = id}。 */
    int softDelete(@Param("familyId") long familyId,
                   @Param("diaryId") long diaryId,
                   @Param("deletedBy") long deletedBy,
                   @Param("now") long now);
}
