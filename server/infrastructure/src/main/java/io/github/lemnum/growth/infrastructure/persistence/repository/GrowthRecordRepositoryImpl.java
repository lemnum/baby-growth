package io.github.lemnum.growth.infrastructure.persistence.repository;

import io.github.lemnum.growth.application.port.GrowthStore;
import io.github.lemnum.growth.common.domain.growth.GrowthRecord;
import io.github.lemnum.growth.common.domain.growth.GrowthRecordRepository;
import io.github.lemnum.growth.common.domain.shared.DomainException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Repository;

/**
 * 生长记录仓储实现：把已校验的 {@link GrowthRecord} 翻译成既有 {@link GrowthStore} 写语句。
 *
 * <p>不改表、不改语义：同一天一条由唯一索引兜底（并发下两端口都能过掉预查），
 * 唯一键冲突与预查命中统一抛 5017；CAS 影响 0 行抛 4006。
 */
@Repository
public class GrowthRecordRepositoryImpl implements GrowthRecordRepository {

    private final GrowthStore store;

    public GrowthRecordRepositoryImpl(GrowthStore store) {
        this.store = store;
    }

    @Override
    public long create(long familyId, long childId, GrowthRecord record, long actorUserId, long now) {
        String day = record.getMeasuredOn().iso();
        // 预查只为报错更快、更清楚；真正保证是唯一索引
        if (store.existsOnDate(childId, day, null)) {
            throw dayTaken();
        }
        try {
            return store.create(familyId, childId, day, record.getHeightMm(), record.getWeightG(),
                    record.getHeadMm(), actorUserId, now);
        } catch (DuplicateKeyException ex) {
            throw dayTaken();
        }
    }

    @Override
    public void update(long familyId, long childId, long recordId, GrowthRecord record, long now) {
        String day = record.getMeasuredOn().iso();
        // 排除自己：只改身高不改日期时，不能被他自己的那一行挡住
        if (store.existsOnDate(childId, day, recordId)) {
            throw dayTaken();
        }
        boolean updated;
        try {
            updated = store.update(familyId, childId, recordId, day, record.getHeightMm(),
                    record.getWeightG(), record.getHeadMm(), now);
        } catch (DuplicateKeyException ex) {
            throw dayTaken();
        }
        if (!updated) {
            // 读详情到写下去之间被别人删了：404 而不是"改成功了"
            throw recordMissing();
        }
    }

    @Override
    public void softDelete(long familyId, long childId, long recordId, long actorUserId, long now) {
        if (!store.softDelete(familyId, childId, recordId, actorUserId, now)) {
            throw recordMissing();
        }
    }

    private static DomainException dayTaken() {
        return DomainException.conflict(5017, "这一天已经有记录了，直接改那一条就好");
    }

    private static DomainException recordMissing() {
        return DomainException.notFound(4006, "这条生长记录不存在或已被删除");
    }
}
