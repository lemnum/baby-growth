package io.github.lemnum.growth.application.vaccination;

import io.github.lemnum.growth.common.domain.vaccination.VaccinePlanCalculator;
import io.github.lemnum.growth.application.model.Views.VaccineDoseRow;
import io.github.lemnum.growth.application.model.Views.VaccineRow;
import io.github.lemnum.growth.application.model.Views.VaccineSchemeRow;
import io.github.lemnum.growth.application.port.VaccinationStore;
import java.time.Clock;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 建档物化：宝宝档案建好的那一刻，把「建档就要有」的剂次写进接种表。
 *
 * <p><b>为什么必须物化，而不是打开接种表时按需推导。</b>纯推导能给出一张看着完整的表，
 * 但"这一剂打了 / 这一剂不打了"没有地方落——那两条状态只能挂在行上。要么再开一张覆盖表
 * 让列表去 UNION，要么就在这里插行。插行是这两者里唯一不需要第二套状态来源的做法。
 *
 * <p><b>判定看字段，不看品种分类。</b>{@code vaccine.auto_add} 与 {@code vaccine_scheme.auto_add}
 * 都等于 1 才写。不用 {@code category='nepi'}：那会把"某个自费苗转免费"变成一次发版，
 * 而它其实只是一行数据。
 *
 * <p><b>一个品种最多写一套方案。</b>五联有"2 月龄起"和"3 月龄起"两套，都写进去就是同一支疫苗
 * 在表里出现两遍、剂次还错开。V17 之后由部分唯一索引保证"最多一个 {@code auto_add=1} 的方案"，
 * 这里再加一道内存里的 {@code seen}，因为索引只约束库里的数据，不约束"某天有人把两个都改成 1"。
 *
 * <p><b>不依赖 {@code VaccinationService}。</b>那个服务依赖 {@code FamilyService} 做成员与宝宝校验，
 * 而这个类由 {@code FamilyService.addChild} 调用——互相注入就是一个构造器环。这里只要目录与
 * 接种表两个只读/写入能力，用 {@link VaccinationStore} 足够。
 */
@Service
public class VaccinationInitializer {

    private static final Logger log = LoggerFactory.getLogger(VaccinationInitializer.class);

    private final VaccinationStore store;
    private final Clock clock;

    public VaccinationInitializer(VaccinationStore store, Clock clock) {
        this.store = store;
        this.clock = clock;
    }

    /**
     * 写入选定剂次，返回实际写入行数。
     *
     * <p>调用方必须已经在事务里（{@code FamilyService.addChild} 是 {@code @Transactional}）：
     * 档案插入成功、接种行写入失败时要整体回滚。留下一个"宝宝在、接种表空"的档案，
     * 比建档直接失败更难查——用户以为功能坏了，日志里却什么都没有。
     *
     * <p>{@code offset_days} 一律 0、{@code planned_on} 一律 null：计划日交给读路径按
     * 「生日 + 剂次月龄」派生。这样家长后来改生日，整张计划跟着走，不需要任何回填。
     */
    @Transactional
    public int initialize(long familyId, long childId, long userId) {
        List<VaccineRow> vaccines = store.listVaccines(null, null);
        if (vaccines.isEmpty()) {
            // 目录为空说明种子没进去。不抛异常：接种表是附属功能，不该让"建档"整件事失败
            log.warn("疫苗目录为空，跳过建档物化 familyId={} childId={}", familyId, childId);
            return 0;
        }

        Map<Long, VaccineRow> vaccineById = new HashMap<>();
        for (VaccineRow vaccine : vaccines) {
            vaccineById.put(vaccine.id(), vaccine);
        }

        Map<Long, List<VaccineDoseRow>> dosesByScheme = new HashMap<>();
        for (VaccineDoseRow dose : store.listAllDoses()) {
            dosesByScheme.computeIfAbsent(dose.schemeId(), key -> new ArrayList<>()).add(dose);
        }

        long now = clock.millis();
        Set<Long> seenVaccines = new HashSet<>();
        int written = 0;
        for (VaccineSchemeRow scheme : store.listAllSchemes()) {
            if (scheme.autoAdd() != 1) {
                continue;
            }
            VaccineRow vaccine = vaccineById.get(scheme.vaccineId());
            if (vaccine == null || vaccine.autoAdd() != 1) {
                continue;
            }
            if (!seenVaccines.add(vaccine.id())) {
                // 同一品种的第二套自动方案：只写第一套（设计稿 §2.5 的"最多一个"）
                log.warn("品种 {} 有多个 auto_add=1 的方案，已跳过 schemeId={}",
                        vaccine.code(), scheme.id());
                continue;
            }
            List<VaccineDoseRow> doses = dosesByScheme.getOrDefault(scheme.id(), List.of());
            if (doses.isEmpty()) {
                log.warn("方案 {} 没有剂次，跳过建档物化 vaccine={}", scheme.id(), vaccine.code());
                continue;
            }

            int total = doses.size();
            String groupKey = "grp_a_" + scheme.id();
            String groupTitle = vaccine.name() + " " + VaccinePlanCalculator.doseRangeLabel(1, total, total);
            for (VaccineDoseRow dose : doses) {
                store.create(new VaccinationStore.NewItem(familyId, childId,
                        "auto", groupKey, groupTitle,
                        vaccine.id(), scheme.id(), null,
                        dose.doseNo(), null, null, 0, userId, now));
                written++;
            }
        }

        log.info("建档物化接种计划 familyId={} childId={} 品种={} 剂次={} by={}",
                familyId, childId, seenVaccines.size(), written, userId);
        return written;
    }
}
