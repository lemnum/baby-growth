package io.github.lemnum.growth.infrastructure.persistence.repository;

import io.github.lemnum.growth.application.model.Views.VaccinationRow;
import io.github.lemnum.growth.application.port.VaccinationStore;
import io.github.lemnum.growth.common.domain.shared.CivilDay;
import io.github.lemnum.growth.common.domain.shared.DomainException;
import io.github.lemnum.growth.common.domain.vaccination.DoseMutation;
import io.github.lemnum.growth.common.domain.vaccination.VaccinationGroup;
import io.github.lemnum.growth.common.domain.vaccination.VaccinationGroupRepository;
import io.github.lemnum.growth.common.domain.vaccination.VaccineDoseEntry;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Repository;

/**
 * 接种组聚合的仓储实现：行 ↔ 聚合的重建与写指令翻译。
 *
 * <p>底层仍复用 {@link VaccinationStore} 与既有 Mapper SQL（含全部 CAS 条件），
 * 不改表、不改语义；聚合只产出"做什么"，这里负责"用哪条带条件的 UPDATE 做"。
 * 任何一步影响 0 行即抛领域异常（状态迁移 5022 / 单条移除 4011），由事务回滚整批指令。
 */
@Repository
public class VaccinationGroupRepositoryImpl implements VaccinationGroupRepository {

    private final VaccinationStore store;

    public VaccinationGroupRepositoryImpl(VaccinationStore store) {
        this.store = store;
    }

    @Override
    public VaccinationGroup findGroup(long familyId, long childId, String groupKey, CivilDay birthday) {
        List<VaccinationRow> rows = store.listByGroup(familyId, childId, groupKey);
        if (rows.isEmpty()) {
            return null;
        }
        return toAggregate(familyId, childId, groupKey, birthday, rows);
    }

    @Override
    public VaccinationGroup findGroupOfItem(long familyId, long childId, long itemId, CivilDay birthday) {
        Optional<VaccinationRow> row = store.find(familyId, childId, itemId);
        if (row.isEmpty()) {
            return null;
        }
        String groupKey = row.get().groupKey();
        if (groupKey == null) {
            return null;
        }
        List<VaccinationRow> rows = store.listByGroup(familyId, childId, groupKey);
        if (rows.isEmpty()) {
            return null;
        }
        return toAggregate(familyId, childId, groupKey, birthday, rows);
    }

    @Override
    public void save(VaccinationGroup group) {
        for (DoseMutation m : group.drainMutations()) {
            switch (m.getType()) {
                case MARK_DONE -> apply(
                        store.markDone(group.getFamilyId(), group.getChildId(), m.getItemId(),
                                m.getFromStatus(), m.getVaccinatedOn(), m.getPlace(), m.getNote(),
                                m.getActorUserId(), m.getNow()));
                case UNDO_DONE -> apply(
                        store.undoDone(group.getFamilyId(), group.getChildId(), m.getItemId(), m.getNow()));
                case MARK_SKIPPED -> apply(
                        store.markSkipped(group.getFamilyId(), group.getChildId(), m.getItemId(),
                                m.getSkipReason(), m.getNow()));
                case UNSKIP -> apply(
                        store.unskip(group.getFamilyId(), group.getChildId(), m.getItemId(), m.getNow()));
                case UPDATE_PLAN -> apply(
                        store.updatePlan(group.getFamilyId(), group.getChildId(), m.getItemId(),
                                m.getPlannedOn(), m.getOffsetDays(), m.getNow()));
                case SHIFT_OFFSET -> apply(
                        store.shiftOffset(group.getFamilyId(), group.getChildId(), m.getItemId(),
                                m.getDeltaDays(), m.getNow()));
                case SOFT_DELETE -> {
                    boolean ok = store.softDelete(group.getFamilyId(), group.getChildId(), m.getItemId(),
                            m.getActorUserId(), m.getNow());
                    if (!ok) {
                        throw DomainException.notFound(4011, "接种计划项不存在或已被移除");
                    }
                }
                case SOFT_DELETE_GROUP -> store.softDeleteGroup(group.getFamilyId(), group.getChildId(),
                        m.getGroupKey(), m.getActorUserId(), m.getNow());
                default -> throw new IllegalStateException("未支持的接种聚合写指令：" + m.getType());
            }
        }
    }

    private static void apply(boolean affected) {
        if (!affected) {
            // CAS 影响 0 行：另一台设备刚改过这一剂，让前端刷新而不是假装成功
            throw DomainException.conflict(5022, "这一剂的状态刚被改过，请刷新后重试");
        }
    }

    private static VaccinationGroup toAggregate(long familyId, long childId, String groupKey,
                                                CivilDay birthday, List<VaccinationRow> rows) {
        List<VaccineDoseEntry> entries = new ArrayList<>(rows.size());
        for (VaccinationRow row : rows) {
            entries.add(new VaccineDoseEntry(
                    row.id(),
                    row.doseNo(),
                    row.status(),
                    row.source(),
                    titleOf(row),
                    row.plannedOn(),
                    row.offsetDays(),
                    row.doseAgeMonth(),
                    row.vaccinatedOn(),
                    row.place(),
                    row.note(),
                    row.skipReason()));
        }
        return VaccinationGroup.reconstruct(familyId, childId, groupKey, birthday, entries);
    }

    private static String titleOf(VaccinationRow row) {
        if (row.vaccineName() != null) {
            return row.vaccineName();
        }
        return row.customName() == null ? "" : row.customName();
    }
}
