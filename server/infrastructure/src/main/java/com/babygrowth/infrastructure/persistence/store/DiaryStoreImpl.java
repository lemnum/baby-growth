package com.babygrowth.infrastructure.persistence.store;

import com.babygrowth.application.model.Views.DiaryCard;
import com.babygrowth.application.port.DiaryStore;
import com.babygrowth.infrastructure.persistence.entity.Diary;
import com.babygrowth.infrastructure.persistence.mapper.DiaryMapper;
import java.util.List;
import org.springframework.stereotype.Component;

/** {@link DiaryStore} 的 MyBatis 实现。 */
@Component
public class DiaryStoreImpl implements DiaryStore {

    private final DiaryMapper diaryMapper;

    public DiaryStoreImpl(DiaryMapper diaryMapper) {
        this.diaryMapper = diaryMapper;
    }

    @Override
    public long createDiary(long familyId, long childId, long authorMemberId, long authorUserId,
                            String title, String textContent, int imageCount, long postTime,
                            String auditStatus, long now) {
        Diary diary = Diary.of(new Diary.Draft(familyId, childId, authorMemberId, authorUserId,
                title, textContent, imageCount, postTime, auditStatus, now));
        diaryMapper.insert(diary);
        return diary.getId();
    }

    @Override
    public List<DiaryCard> pageTimeline(long childId, long viewerUserId,
                                        Long cursorTime, Long cursorId, int limit) {
        return diaryMapper.pageTimeline(childId, viewerUserId, cursorTime, cursorId, limit);
    }
}
