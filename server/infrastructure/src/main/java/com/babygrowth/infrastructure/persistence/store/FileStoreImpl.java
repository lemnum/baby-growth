package com.babygrowth.infrastructure.persistence.store;

import com.babygrowth.application.model.Views.FileAssetView;
import com.babygrowth.application.model.Views.ImageRef;
import com.babygrowth.application.model.Views.OrphanAsset;
import com.babygrowth.application.model.Views.PurgeCandidate;
import com.babygrowth.application.port.FileStore;
import com.babygrowth.infrastructure.persistence.entity.FileAsset;
import com.babygrowth.infrastructure.persistence.mapper.FileAssetMapper;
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
        FileAsset asset = FileAsset.of(new FileAsset.Draft(familyId, path, url, size, mime,
                width, height, uploaderId, now));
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
    public void insertDiaryImage(long diaryId, long fileId, int sortNo, int width, int height) {
        mapper.insertDiaryImage(diaryId, fileId, sortNo, width, height);
    }

    @Override
    public List<ImageRef> listImages(long diaryId) {
        return mapper.listImages(diaryId);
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
