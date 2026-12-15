package io.github.lemnum.growth.infrastructure.persistence.store;

import io.github.lemnum.growth.application.model.Views.FileAssetView;
import io.github.lemnum.growth.application.model.Views.ImageRef;
import io.github.lemnum.growth.application.model.Views.OrphanAsset;
import io.github.lemnum.growth.application.model.Views.PurgeCandidate;
import io.github.lemnum.growth.application.port.FileStore;
import io.github.lemnum.growth.infrastructure.persistence.entity.FileAsset;
import io.github.lemnum.growth.infrastructure.persistence.mapper.FileAssetMapper;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Component;

/** {@link FileStore} 的 MyBatis 实现。 */
@Component
public class FileStoreImpl implements FileStore {

    private final FileAssetMapper mapper;

    public FileStoreImpl(FileAssetMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public long insertAsset(long familyId, String path, String url, long size, String mime,
                            int width, int height, long uploaderId, long now) {
        // 上传不审（审核搬到发布时），所以此刻这张图只能是"待审"。
        // 写 pass 会让详情页把还没看过的图标成已通过，比不写更糟
        FileAsset asset = FileAsset.of(new FileAsset.Draft(familyId, path, url, size, mime,
                width, height, uploaderId, "auditing", now));
        mapper.insert(asset);
        return asset.getId();
    }

    @Override
    public boolean bindToDiary(long fileId, long diaryId, long familyId, long uploaderId) {
        return mapper.bindToDiary(fileId, diaryId, familyId, uploaderId) > 0;
    }

    @Override
    public Optional<FileAssetView> findAsset(long fileId) {
        return Optional.ofNullable(mapper.findAsset(fileId));
    }

    @Override
    public boolean markVariants(long fileId, String previewPath, String previewUrl,
                                String thumbPath, String thumbUrl) {
        return mapper.markVariants(fileId, previewPath, previewUrl, thumbPath, thumbUrl) == 1;
    }

    @Override
    public void clearVariants(long fileId) {
        mapper.clearVariants(fileId);
    }

    @Override
    public void markVariantFailure(long fileId, String error) {
        // 原因只留最后 200 字：ffmpeg 的 stderr 可能是一整屏，写进 SQLite 是纯噪音
        String trimmed = error == null ? "unknown" : (error.length() > 200 ? error.substring(0, 200) : error);
        mapper.markVariantFailure(fileId, trimmed);
    }

    @Override
    public List<FileAssetView> findVariantCandidates(int maxAttempts, int limit) {
        return mapper.findVariantCandidates(maxAttempts, limit);
    }

    @Override
    public void insertDiaryImage(long diaryId, long fileId, int sortNo, int width, int height) {
        mapper.insertDiaryImage(diaryId, fileId, sortNo, width, height);
    }

    @Override
    public List<ImageRef> listImages(long diaryId) {
        return mapper.listImages(diaryId);
    }

    @Override
    public void clearDiaryImages(long diaryId) {
        mapper.clearDiaryImages(diaryId);
    }

    @Override
    public boolean detachFromDiary(long diaryId, long fileId) {
        return mapper.detachFromDiary(diaryId, fileId) > 0;
    }

    @Override
    public void markImageAudit(long fileId, String status, String reason) {
        // 影响 0 行是正常结局：审核期间图被回收/日记被删，迟到的结论无处可写，不必当成错误
        mapper.markImageAudit(fileId, status, reason);
    }

    @Override
    public List<OrphanAsset> findOrphans(long cutoff, int limit) {
        return mapper.findOrphans(cutoff, limit);
    }

    @Override
    public List<OrphanAsset> findRecycledOrphans(long since, int limit) {
        return mapper.findRecycledOrphans(since, limit);
    }

    @Override
    public boolean recycleOrphan(long fileId, long now) {
        return mapper.recycleOrphan(fileId, now) > 0;
    }

    @Override
    public int recycleForDiary(long diaryId, long purgeAt, long now, Long deletedByUserId) {
        return mapper.recycleForDiary(diaryId, purgeAt, now, deletedByUserId);
    }

    @Override
    public int restoreForDiary(long diaryId) {
        return mapper.restoreForDiary(diaryId);
    }

    @Override
    public List<Integer> findPurgedSortNos(long diaryId) {
        return mapper.findPurgedSortNos(diaryId);
    }

    @Override
    public int expireRecycledOfFamily(long familyId, long now) {
        return mapper.expireRecycledOfFamily(familyId, now);
    }

    @Override
    public List<PurgeCandidate> findPurgeCandidates(long now, int limit) {
        return mapper.findPurgeCandidates(now, limit);
    }

    @Override
    public boolean markPurged(long fileId, long now) {
        return mapper.markPurged(fileId, now) > 0;
    }

    @Override
    public boolean revertPurged(long fileId) {
        return mapper.revertPurged(fileId) > 0;
    }
}
