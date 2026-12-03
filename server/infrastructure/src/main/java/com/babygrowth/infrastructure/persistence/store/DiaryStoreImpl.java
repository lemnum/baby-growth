package com.babygrowth.infrastructure.persistence.store;

import com.babygrowth.application.model.Views.DeletedDiaryRow;
import com.babygrowth.application.model.Views.DiaryCard;
import com.babygrowth.application.model.Views.DiaryRow;
import com.babygrowth.application.port.DiaryStore;
import com.babygrowth.infrastructure.persistence.entity.Diary;
import com.babygrowth.infrastructure.persistence.mapper.DiaryMapper;
import java.util.List;
import java.util.Optional;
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

    @Override
    public Optional<DiaryRow> findRow(long familyId, long diaryId, long viewerUserId) {
        return Optional.ofNullable(diaryMapper.findRow(familyId, diaryId, viewerUserId));
    }

    @Override
    public boolean updateContent(long familyId, long diaryId, String title, String textContent,
                                 String auditStatus, long now) {
        return diaryMapper.updateContent(familyId, diaryId, title, textContent, auditStatus, now) > 0;
    }

    @Override
    public boolean markAudit(long diaryId, String auditStatus, String rejectReason, long now) {
        return diaryMapper.markAudit(diaryId, auditStatus, rejectReason, now) > 0;
    }

    @Override
    public boolean softDelete(long familyId, long diaryId, long deletedByUserId, long purgeAt, long now) {
        return diaryMapper.softDelete(familyId, diaryId, deletedByUserId, purgeAt, now) > 0;
    }

    @Override
    public List<DeletedDiaryRow> pageDeleted(long familyId, long viewerUserId, boolean includeAll,
                                             Long cursorDeletedAt, Long cursorId, int limit, long now) {
        return diaryMapper.pageDeleted(familyId, viewerUserId, includeAll,
                cursorDeletedAt, cursorId, limit, now);
    }

    @Override
    public Optional<DeletedDiaryRow> findDeletedRow(long familyId, long diaryId) {
        return Optional.ofNullable(diaryMapper.findDeletedRow(familyId, diaryId));
    }

    @Override
    public boolean restore(long familyId, long diaryId, long deletedSeq, long now) {
        return diaryMapper.restore(familyId, diaryId, deletedSeq, now) > 0;
    }

    @Override
    public int expireAllDeleted(long familyId, long now) {
        return diaryMapper.expireAllDeleted(familyId, now);
    }
}
