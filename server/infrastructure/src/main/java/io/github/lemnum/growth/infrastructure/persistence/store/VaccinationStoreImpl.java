package io.github.lemnum.growth.infrastructure.persistence.store;

import io.github.lemnum.growth.application.model.Views.DiseaseRow;
import io.github.lemnum.growth.application.model.Views.VaccinationRow;
import io.github.lemnum.growth.application.model.Views.VaccineDoseRow;
import io.github.lemnum.growth.application.model.Views.VaccineRow;
import io.github.lemnum.growth.application.model.Views.VaccineSchemeRow;
import io.github.lemnum.growth.application.port.VaccinationStore;
import io.github.lemnum.growth.infrastructure.persistence.entity.ChildVaccination;
import io.github.lemnum.growth.infrastructure.persistence.mapper.ChildVaccinationMapper;
import io.github.lemnum.growth.infrastructure.persistence.mapper.VaccineCatalogMapper;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * {@link VaccinationStore} 的 MyBatis 实现。
 *
 * <p>这一层只做两件事：把端口的入参翻译成 SQL 参数，把影响行数翻译成 boolean。
 * 它<b>不</b>判断"能不能加""顺序对不对""日期合不合法"——那些是用例层的事，
 * 两处都判会出现"到底是谁拒绝了这次写"说不清的情况（与生长记录同一条分工）。
 */
@Component
public class VaccinationStoreImpl implements VaccinationStore {

    private final ChildVaccinationMapper vaccinations;
    private final VaccineCatalogMapper catalog;

    public VaccinationStoreImpl(ChildVaccinationMapper vaccinations, VaccineCatalogMapper catalog) {
        this.vaccinations = vaccinations;
        this.catalog = catalog;
    }

    // ------------------------------------------------------------------ 目录

    @Override
    public Optional<VaccineRow> findVaccine(long vaccineId) {
        return Optional.ofNullable(catalog.findVaccine(vaccineId));
    }

    @Override
    public List<VaccineRow> listVaccines(String category, String keyword) {
        return catalog.listVaccines(category, keyword);
    }

    @Override
    public List<VaccineSchemeRow> listSchemes(long vaccineId) {
        return catalog.listSchemes(vaccineId);
    }

    @Override
    public List<VaccineSchemeRow> listAllSchemes() {
        return catalog.listAllSchemes();
    }

    @Override
    public List<VaccineDoseRow> listDoses(long schemeId) {
        return catalog.listDoses(schemeId);
    }

    @Override
    public List<VaccineDoseRow> listAllDoses() {
        return catalog.listAllDoses();
    }

    @Override
    public List<DiseaseRow> listDiseasesOfVaccine(long vaccineId) {
        return catalog.listDiseasesOfVaccine(vaccineId);
    }

    @Override
    public Optional<DiseaseRow> findDisease(long diseaseId) {
        return Optional.ofNullable(catalog.findDisease(diseaseId));
    }

    @Override
    public List<VaccineRow> listVaccinesOfDisease(long diseaseId) {
        return catalog.listVaccinesOfDisease(diseaseId);
    }

    // ------------------------------------------------------------------ 宝宝接种表

    @Override
    public List<VaccinationRow> listByChild(long childId) {
        return vaccinations.listByChild(childId);
    }

    @Override
    public Optional<VaccinationRow> find(long familyId, long childId, long itemId) {
        return Optional.ofNullable(vaccinations.findOne(familyId, childId, itemId));
    }

    @Override
    public List<VaccinationRow> listByGroup(long familyId, long childId, String groupKey) {
        return vaccinations.listByGroup(familyId, childId, groupKey);
    }

    @Override
    public long create(NewItem item) {
        ChildVaccination row = ChildVaccination.of(new ChildVaccination.Draft(
                item.familyId(), item.childId(), item.source(),
                item.groupKey(), item.groupTitle(),
                item.vaccineId(), item.schemeId(), item.customName(),
                item.doseNo(), item.doseTotal(),
                item.plannedOn(), item.offsetDays(),
                item.createdBy(), item.now()));
        // 本表没有唯一索引（设计稿 D6），所以这里不会有 DuplicateKeyException 需要翻译；
        // 重复添加是"先查一次 + 弹窗确认"处理的，不是靠数据库拒绝
        vaccinations.insert(row);
        return row.getId();
    }

    @Override
    public boolean markDone(long familyId, long childId, long itemId, String fromStatus,
                            String vaccinatedOn, String place, String note, long userId, long now) {
        return vaccinations.markDone(familyId, childId, itemId, fromStatus,
                vaccinatedOn, place, note, userId, now) > 0;
    }

    @Override
    public boolean undoDone(long familyId, long childId, long itemId, long now) {
        return vaccinations.undoDone(familyId, childId, itemId, now) > 0;
    }

    @Override
    public boolean markSkipped(long familyId, long childId, long itemId, String skipReason, long now) {
        return vaccinations.markSkipped(familyId, childId, itemId, skipReason, now) > 0;
    }

    @Override
    public boolean unskip(long familyId, long childId, long itemId, long now) {
        return vaccinations.unskip(familyId, childId, itemId, now) > 0;
    }

    @Override
    public boolean updatePlan(long familyId, long childId, long itemId,
                              String plannedOn, int offsetDays, long now) {
        return vaccinations.updatePlan(familyId, childId, itemId, plannedOn, offsetDays, now) > 0;
    }

    @Override
    public boolean shiftOffset(long familyId, long childId, long itemId, int delta, long now) {
        return vaccinations.shiftOffset(familyId, childId, itemId, delta, now) > 0;
    }

    @Override
    public boolean softDelete(long familyId, long childId, long itemId, long userId, long now) {
        return vaccinations.softDelete(familyId, childId, itemId, userId, now) > 0;
    }

    @Override
    public int softDeleteGroup(long familyId, long childId, String groupKey, long userId, long now) {
        return vaccinations.softDeleteGroup(familyId, childId, groupKey, userId, now);
    }
}
