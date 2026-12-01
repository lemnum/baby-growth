package com.babygrowth.infrastructure.persistence.mapper;

import com.babygrowth.application.model.Views.DiaryCard;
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
}
