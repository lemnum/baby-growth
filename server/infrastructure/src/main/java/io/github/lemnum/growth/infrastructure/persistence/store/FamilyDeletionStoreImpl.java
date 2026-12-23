package io.github.lemnum.growth.infrastructure.persistence.store;

import io.github.lemnum.growth.application.model.Views.FamilyLifecycle;
import io.github.lemnum.growth.application.port.FamilyDeletionStore;
import io.github.lemnum.growth.infrastructure.persistence.mapper.FamilyDeletionMapper;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Component;

/** {@link FamilyDeletionStore} 的 MyBatis 实现。每个方法都是一条 SQL，判断全在用例层。 */
@Component
public class FamilyDeletionStoreImpl implements FamilyDeletionStore {

    private final FamilyDeletionMapper mapper;

    public FamilyDeletionStoreImpl(FamilyDeletionMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public Optional<FamilyLifecycle> findLifecycle(long familyId) {
        return Optional.ofNullable(mapper.findLifecycle(familyId));
    }

    @Override
    public boolean freeze(long familyId, long freezeAt, long purgeAvailableAt, long by) {
        return mapper.freeze(familyId, freezeAt, purgeAvailableAt, by) == 1;
    }

    @Override
    public boolean unfreeze(long familyId, long now) {
        return mapper.unfreeze(familyId, now) == 1;
    }

    @Override
    public boolean claimForPurge(long familyId, long now) {
        return mapper.claimForPurge(familyId, now) == 1;
    }

    @Override
    public int ejectMembers(long familyId, long now) {
        return mapper.ejectMembers(familyId, now);
    }

    @Override
    public void zeroMembers(long familyId, long now) {
        mapper.zeroMembers(familyId, now);
    }

    @Override
    public int revokePendingInvites(long familyId) {
        return mapper.revokePendingInvites(familyId);
    }

    @Override
    public boolean isEmptyFamily(long familyId) {
        return mapper.countNonEmptySignals(familyId) == 0;
    }

    @Override
    public List<Long> findPendingPurge(int limit) {
        return mapper.findPendingPurge(limit);
    }

    @Override
    public int purgeDiaries(long familyId, int limit, long now, long operatorId) {
        return mapper.purgeDiaries(familyId, limit, now, operatorId);
    }

    @Override
    public int purgeLikes(long familyId, int limit, long now) {
        return mapper.purgeLikes(familyId, limit, now);
    }

    @Override
    public int purgeComments(long familyId, int limit, long now) {
        return mapper.purgeComments(familyId, limit, now);
    }

    @Override
    public int recycleAssets(long familyId, int limit, long purgeAt, long now) {
        return mapper.recycleAssets(familyId, limit, purgeAt, now);
    }

    @Override
    public int purgeGrowthRecords(long familyId, int limit, long now, long operatorId) {
        return mapper.purgeGrowthRecords(familyId, limit, now, operatorId);
    }

    @Override
    public int purgeSmallTables(long familyId, long now, long operatorId) {
        // 六张小表串着跑：一个家庭最多几十行，分多次往返比一条 union 更可读，差的那点时间不值一提
        int limit = 500;
        int affected = mapper.purgeChildren(familyId, limit, now, operatorId);
        affected += mapper.purgeDiaryChildren(familyId, limit);
        affected += mapper.purgeBindings(familyId, limit, now);
        affected += mapper.purgeRelations(familyId, limit, now);
        affected += mapper.purgeInvites(familyId, limit, now);
        // 接种表一并清：它挂在孩子名下，孩子清了它不清就是永远查不到、也永远删不掉的孤儿行
        affected += mapper.purgeVaccinations(familyId, limit, now, operatorId);
        return affected;
    }

    @Override
    public boolean hasLeftover(long familyId) {
        return mapper.countLeftover(familyId) == 1;
    }

    @Override
    public boolean finish(long familyId, long by, long now) {
        return mapper.finish(familyId, by, now) == 1;
    }
}
