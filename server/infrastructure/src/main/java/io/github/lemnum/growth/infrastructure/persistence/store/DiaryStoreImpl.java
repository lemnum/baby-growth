package io.github.lemnum.growth.infrastructure.persistence.store;

import io.github.lemnum.growth.application.model.Views.DeletedDiaryRow;
import io.github.lemnum.growth.application.model.Views.DiaryCalendarDay;
import io.github.lemnum.growth.application.model.Views.DiaryCard;
import io.github.lemnum.growth.application.model.Views.DiaryChildRef;
import io.github.lemnum.growth.application.model.Views.DiaryRow;
import io.github.lemnum.growth.application.port.DiaryStore;
import io.github.lemnum.growth.infrastructure.persistence.entity.Diary;
import io.github.lemnum.growth.infrastructure.persistence.entity.DiaryChild;
import io.github.lemnum.growth.infrastructure.persistence.mapper.DiaryChildMapper;
import io.github.lemnum.growth.infrastructure.persistence.mapper.DiaryMapper;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.springframework.stereotype.Component;

/** {@link DiaryStore} 的 MyBatis 实现。 */
@Component
public class DiaryStoreImpl implements DiaryStore {

    private final DiaryMapper diaryMapper;
    private final DiaryChildMapper diaryChildMapper;

    public DiaryStoreImpl(DiaryMapper diaryMapper, DiaryChildMapper diaryChildMapper) {
        this.diaryMapper = diaryMapper;
        this.diaryChildMapper = diaryChildMapper;
    }

    @Override
    public long createDiary(long familyId, List<Long> childIds, long authorMemberId, long authorUserId,
                            String title, String textContent, int imageCount, long postTime,
                            String locationName, String locationAddress,
                            Double locationLat, Double locationLng,
                            String auditStatus, String titleAuditStatus, String textAuditStatus,
                            long now) {
        Diary diary = Diary.of(new Diary.Draft(familyId, childIds.get(0), authorMemberId, authorUserId,
                title, textContent, imageCount, postTime,
                locationName, locationAddress, locationLat, locationLng,
                auditStatus, titleAuditStatus, textAuditStatus, now));
        diaryMapper.insert(diary);
        long diaryId = diary.getId();
        for (int i = 0; i < childIds.size(); i++) {
            diaryChildMapper.insert(DiaryChild.of(new DiaryChild.Draft(
                    diaryId, familyId, childIds.get(i), i == 0, now)));
        }
        return diaryId;
    }

    @Override
    public List<DiaryChildRef> listChildren(long diaryId) {
        return diaryChildMapper.listChildren(diaryId);
    }

    @Override
    public boolean isLinked(long diaryId, long childId) {
        return diaryChildMapper.findActiveChildIds(diaryId).contains(childId);
    }

    @Override
    public void replaceChildren(long familyId, long diaryId, List<Long> childIds, long now) {
        long primary = childIds.get(0);
        // 先解除被移除的（写 deleted_seq = id），剩下的就是保留集合；
        // 再只插入新增的关联——保留行不重建，created_at 不丢，也不会撞唯一索引
        diaryChildMapper.softDeleteNotIn(diaryId, childIds);
        Set<Long> existing = new HashSet<>(diaryChildMapper.findActiveChildIds(diaryId));
        for (long childId : childIds) {
            if (!existing.contains(childId)) {
                diaryChildMapper.insert(DiaryChild.of(new DiaryChild.Draft(
                        diaryId, familyId, childId, childId == primary, now)));
            }
        }
        diaryChildMapper.markPrimary(diaryId, primary);
        diaryMapper.updatePrimaryChild(familyId, diaryId, primary, now);
    }

    @Override
    public List<DiaryCard> pageTimeline(long childId, long viewerUserId,
                                        Long fromMillis, Long toMillis,
                                        Long cursorTime, Long cursorId, int limit) {
        return diaryMapper.pageTimeline(childId, viewerUserId, fromMillis, toMillis,
                cursorTime, cursorId, limit);
    }

    @Override
    public List<DiaryCard> searchTimeline(long childId, long viewerUserId, String pattern,
                                          Long cursorTime, Long cursorId, int limit) {
        return diaryMapper.searchTimeline(childId, viewerUserId, pattern, cursorTime, cursorId, limit);
    }

    @Override
    public List<DiaryCalendarDay> calendar(long childId, long viewerUserId, int tzOffsetMinutes) {
        return diaryMapper.calendar(childId, viewerUserId, tzOffsetMinutes);
    }

    @Override
    public List<DiaryCard> onThisDay(long childId, long viewerUserId, String monthDay,
                                     long todayStart, Long excludeDiaryId,
                                     int tzOffsetMinutes, int limit) {
        return diaryMapper.onThisDay(childId, viewerUserId, monthDay, todayStart, excludeDiaryId,
                tzOffsetMinutes, limit);
    }

    @Override
    public Optional<DiaryRow> findRow(long familyId, long diaryId, long viewerUserId,
                                      Long viewChildId) {
        return Optional.ofNullable(diaryMapper.findRow(familyId, diaryId, viewerUserId, viewChildId));
    }

    @Override
    public boolean updateContent(long familyId, long diaryId, String title, String textContent,
                                 long postTime,
                                 String locationName, String locationAddress,
                                 Double locationLat, Double locationLng,
                                 String titleAuditStatus, String titleAuditReason,
                                 String textAuditStatus, String textAuditReason,
                                 boolean clearManualAudit, long now) {
        if (diaryMapper.updateContent(familyId, diaryId, title, textContent, postTime,
                locationName, locationAddress, locationLat, locationLng,
                titleAuditStatus, titleAuditReason, textAuditStatus, textAuditReason,
                clearManualAudit, now) == 0) {
            return false;
        }
        // 聚合跟着重算：这一次改动可能只动了标题，但 audit_status 是全局可见性的依据
        diaryMapper.refreshAudit(diaryId, now);
        return true;
    }

    @Override
    public void updateImageCount(long diaryId, int imageCount, long now) {
        diaryMapper.updateImageCount(diaryId, imageCount, now);
    }

    @Override
    public boolean markTitleAudit(long diaryId, String status, String reason, long now) {
        if (diaryMapper.markTitleAudit(diaryId, status, reason, now) == 0) {
            return false;
        }
        // 两条 UPDATE 而不是一条：SET 子句里读不到刚写的值，合在一起算出来的聚合会慢一拍
        diaryMapper.refreshAudit(diaryId, now);
        return true;
    }

    @Override
    public boolean markTextAudit(long diaryId, String status, String reason, long now) {
        if (diaryMapper.markTextAudit(diaryId, status, reason, now) == 0) {
            return false;
        }
        diaryMapper.refreshAudit(diaryId, now);
        return true;
    }

    @Override
    public void refreshAudit(long diaryId, long now) {
        diaryMapper.refreshAudit(diaryId, now);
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
