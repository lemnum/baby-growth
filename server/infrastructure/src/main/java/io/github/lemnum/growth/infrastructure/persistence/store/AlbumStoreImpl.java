package io.github.lemnum.growth.infrastructure.persistence.store;

import io.github.lemnum.growth.application.model.Views.AlbumImage;
import io.github.lemnum.growth.application.model.Views.AlbumMonth;
import io.github.lemnum.growth.application.model.Views.AlbumTodayImage;
import io.github.lemnum.growth.application.model.Views.AlbumTodaySummary;
import io.github.lemnum.growth.application.port.AlbumStore;
import io.github.lemnum.growth.infrastructure.persistence.mapper.AlbumMapper;
import java.util.List;
import org.springframework.stereotype.Repository;

/**
 * {@link AlbumStore} 的实现：两个查询都是只读，直接转发，不做任何加工。
 *
 * <p>刻意不在这里做"时区换算"或"排序修正"——那两件事一旦分散到两层，
 * 就再也说不清"最后生效的是哪个时区"。
 */
@Repository
public class AlbumStoreImpl implements AlbumStore {

    private final AlbumMapper mapper;

    public AlbumStoreImpl(AlbumMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public List<AlbumMonth> listMonths(long familyId, long viewerUserId, Long childId,
                                       int tzOffsetMinutes, int limit) {
        return mapper.listMonths(familyId, viewerUserId, childId, tzOffsetMinutes, limit);
    }

    @Override
    public List<AlbumImage> pageImages(long familyId, long viewerUserId, Long childId,
                                       Long fromMillis, Long toMillis,
                                       Long cursorTime, Long cursorDiaryId, Integer cursorSortNo,
                                       int tzOffsetMinutes, int limit) {
        return mapper.pageImages(familyId, viewerUserId, childId, fromMillis, toMillis,
                cursorTime, cursorDiaryId, cursorSortNo, tzOffsetMinutes, limit);
    }

    /**
     * 张数与封面分两条 SQL 取：同一个只读事务里前后脚执行，量级都是"往年同一天"的几张到几十张。
     * 张数为 0 就不取封面——省一次必然为空的查询，也保证空时封面恒为空列表。
     */
    @Override
    public AlbumTodaySummary todaySummary(long familyId, long viewerUserId, Long childId,
                                          String monthDay, long todayStart,
                                          int tzOffsetMinutes, int coverLimit) {
        int count = mapper.countTodayImages(familyId, viewerUserId, childId,
                monthDay, todayStart, tzOffsetMinutes);
        if (count == 0 || coverLimit <= 0) {
            return new AlbumTodaySummary(count, List.of());
        }
        List<String> covers = mapper.todayCovers(familyId, viewerUserId, childId,
                monthDay, todayStart, tzOffsetMinutes, coverLimit);
        return new AlbumTodaySummary(count, covers);
    }

    @Override
    public List<AlbumTodayImage> todayImages(long familyId, long viewerUserId, Long childId,
                                             String monthDay, long todayStart,
                                             Long cursorTime, Long cursorDiaryId, Integer cursorSortNo,
                                             int tzOffsetMinutes, int limit) {
        return mapper.todayImages(familyId, viewerUserId, childId, monthDay, todayStart,
                cursorTime, cursorDiaryId, cursorSortNo, tzOffsetMinutes, limit);
    }
}
