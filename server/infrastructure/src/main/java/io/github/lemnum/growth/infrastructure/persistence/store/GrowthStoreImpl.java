package io.github.lemnum.growth.infrastructure.persistence.store;

import io.github.lemnum.growth.application.model.Views.GrowthRow;
import io.github.lemnum.growth.application.port.GrowthStore;
import io.github.lemnum.growth.infrastructure.persistence.entity.GrowthRecord;
import io.github.lemnum.growth.infrastructure.persistence.mapper.GrowthRecordMapper;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Component;

/** {@link GrowthStore} 的 MyBatis 实现。 */
@Component
public class GrowthStoreImpl implements GrowthStore {

    private final GrowthRecordMapper mapper;

    public GrowthStoreImpl(GrowthRecordMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public long create(long familyId, long childId, String measuredOn,
                       Integer heightMm, Integer weightG, Integer headMm, long recordedBy, long now) {
        GrowthRecord row = GrowthRecord.of(new GrowthRecord.Draft(familyId, childId, measuredOn,
                heightMm, weightG, headMm, recordedBy, now));
        // 同一天已有记录时这里会抛 DuplicateKeyException（唯一索引 ux_growth_child_day），
        // 不在这一层翻译：端口不认识"409 冲突"这种 HTTP 语义，翻译放在用例层
        mapper.insert(row);
        return row.getId();
    }

    @Override
    public Optional<GrowthRow> find(long familyId, long childId, long recordId) {
        return Optional.ofNullable(mapper.findOne(familyId, childId, recordId));
    }

    @Override
    public List<GrowthRow> page(long childId, int offset, int limit) {
        return mapper.page(childId, offset, limit);
    }

    @Override
    public long count(long childId) {
        return mapper.countByChild(childId);
    }

    @Override
    public List<GrowthRow> listAsc(long childId) {
        return mapper.listAsc(childId);
    }

    @Override
    public boolean update(long familyId, long childId, long recordId, String measuredOn,
                          Integer heightMm, Integer weightG, Integer headMm, long now) {
        return mapper.updateRecord(familyId, childId, recordId, measuredOn,
                heightMm, weightG, headMm, now) > 0;
    }

    @Override
    public boolean softDelete(long familyId, long childId, long recordId, long deletedBy, long now) {
        return mapper.softDelete(familyId, childId, recordId, deletedBy, now) > 0;
    }

    @Override
    public boolean existsOnDate(long childId, String measuredOn, Long excludeRecordId) {
        return mapper.countOnDate(childId, measuredOn, excludeRecordId) > 0;
    }
}
