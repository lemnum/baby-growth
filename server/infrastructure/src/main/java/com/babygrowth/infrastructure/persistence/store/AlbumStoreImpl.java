package com.babygrowth.infrastructure.persistence.store;

import com.babygrowth.application.model.Views.AlbumImage;
import com.babygrowth.application.model.Views.AlbumMonth;
import com.babygrowth.application.port.AlbumStore;
import com.babygrowth.infrastructure.persistence.mapper.AlbumMapper;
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
}
