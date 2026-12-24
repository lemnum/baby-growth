package io.github.lemnum.growth.infrastructure.persistence.repository;

import io.github.lemnum.growth.application.port.DiaryStore;
import io.github.lemnum.growth.common.domain.diary.AuditSegments;
import io.github.lemnum.growth.common.domain.diary.Diary;
import io.github.lemnum.growth.common.domain.diary.DiaryContent;
import io.github.lemnum.growth.common.domain.diary.DiaryEditDecision;
import io.github.lemnum.growth.common.domain.diary.DiaryPlace;
import io.github.lemnum.growth.common.domain.diary.DiaryRepository;
import java.util.List;
import org.springframework.stereotype.Repository;

/**
 * 日记聚合的仓储实现：把聚合/决策翻译成既有 {@link DiaryStore} 的带 CAS 写语句。
 *
 * <p>不改表、不改 SQL 语义：新建仍一次写 diary + N 条 diary_child；编辑仍是一条
 * {@code updateContent}（CAS 在 deleted_seq=0 AND status='normal'）；软删/恢复仍用原 CAS 条件
 * （仅删 {@code deleted_seq=原值} 且 {@code purge_at > now}）。
 * 关联宝宝、图片绑定、换图与回收站冻结属于跨端口动作，留在用例层同一事务里，不进仓储。
 */
@Repository
public class DiaryRepositoryImpl implements DiaryRepository {

    private final DiaryStore store;

    public DiaryRepositoryImpl(DiaryStore store) {
        this.store = store;
    }

    @Override
    public long create(long familyId, List<Long> childIds, long authorMemberId, long authorUserId,
                       Diary diary, long now) {
        DiaryContent content = diary.getContent();
        DiaryPlace place = diary.getPlace();
        AuditSegments segments = diary.getSegments();
        return store.createDiary(familyId, childIds, authorMemberId, authorUserId,
                content.getTitle(), content.getText(), diary.getImageCount(), diary.getPostTime(),
                place == null ? null : place.getName(),
                place == null ? null : place.getAddress(),
                place == null ? null : place.getLatitude(),
                place == null ? null : place.getLongitude(),
                diary.getAuditStatus(), segments.getTitleStatus(), segments.getTextStatus(), now);
    }

    @Override
    public boolean saveEdit(long familyId, Diary diary, DiaryEditDecision decision, long now) {
        DiaryContent content = decision.getContent();
        DiaryPlace place = decision.getPlace();
        return store.updateContent(familyId, diary.getId(),
                content.getTitle(), content.getText(), decision.getPostTime(),
                place == null ? null : place.getName(),
                place == null ? null : place.getAddress(),
                place == null ? null : place.getLatitude(),
                place == null ? null : place.getLongitude(),
                decision.getTitleStatus(), null, decision.getTextStatus(), null,
                decision.getClearManualAudit(), now);
    }

    @Override
    public boolean softDelete(long familyId, long diaryId, long deletedByUserId, long purgeAt, long now) {
        return store.softDelete(familyId, diaryId, deletedByUserId, purgeAt, now);
    }

    @Override
    public boolean restore(long familyId, long diaryId, long deletedSeq, long now) {
        return store.restore(familyId, diaryId, deletedSeq, now);
    }
}
