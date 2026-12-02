package com.babygrowth.infrastructure.persistence.mapper;

import com.babygrowth.application.model.Views.AlbumImage;
import com.babygrowth.application.model.Views.AlbumMonth;
import java.util.List;
import org.apache.ibatis.annotations.Param;

/**
 * 相册查询。只读，没有写方法。
 *
 * <p>所有方法都要求调用方传 {@code viewerUserId}：可见性写在 SQL 里，与时间轴同一条条件。
 */
public interface AlbumMapper {

    /** 月份索引。聚合口径与 {@link #pageImages} 的 month 表达式必须一致，见 XML 里的注释。 */
    List<AlbumMonth> listMonths(@Param("familyId") long familyId,
                                @Param("viewerUserId") long viewerUserId,
                                @Param("childId") Long childId,
                                @Param("tzOffsetMinutes") int tzOffsetMinutes,
                                @Param("limit") int limit);

    /** 图片流。游标三元组 {@code (postTime, diaryId, sortNo)}，全为 null 表示第一页。 */
    List<AlbumImage> pageImages(@Param("familyId") long familyId,
                                @Param("viewerUserId") long viewerUserId,
                                @Param("childId") Long childId,
                                @Param("fromMillis") Long fromMillis,
                                @Param("toMillis") Long toMillis,
                                @Param("cursorTime") Long cursorTime,
                                @Param("cursorDiaryId") Long cursorDiaryId,
                                @Param("cursorSortNo") Integer cursorSortNo,
                                @Param("tzOffsetMinutes") int tzOffsetMinutes,
                                @Param("limit") int limit);
}
