package io.github.lemnum.growth.application.vaccination;

import io.github.lemnum.growth.application.config.SensitiveWordGuard;
import io.github.lemnum.growth.application.error.BizException;
import io.github.lemnum.growth.application.family.FamilyService;
import io.github.lemnum.growth.application.model.Views.ChildView;
import io.github.lemnum.growth.application.model.Views.DiseaseRow;
import io.github.lemnum.growth.application.model.Views.DiseaseVaccineRef;
import io.github.lemnum.growth.application.model.Views.VaccinationAdded;
import io.github.lemnum.growth.application.model.Views.VaccinationCatalogItem;
import io.github.lemnum.growth.application.model.Views.VaccinationDetail;
import io.github.lemnum.growth.application.model.Views.VaccinationDiseaseDetail;
import io.github.lemnum.growth.application.model.Views.VaccinationDoseView;
import io.github.lemnum.growth.application.model.Views.VaccinationDuplicateAlert;
import io.github.lemnum.growth.application.model.Views.VaccinationGap;
import io.github.lemnum.growth.application.model.Views.VaccinationGroupDigest;
import io.github.lemnum.growth.application.model.Views.VaccinationItem;
import io.github.lemnum.growth.application.model.Views.VaccinationNext;
import io.github.lemnum.growth.application.model.Views.VaccinationOrderBlock;
import io.github.lemnum.growth.application.model.Views.VaccinationRemoved;
import io.github.lemnum.growth.application.model.Views.VaccinationRow;
import io.github.lemnum.growth.application.model.Views.VaccinationSchemeView;
import io.github.lemnum.growth.application.model.Views.VaccinationShiftedItem;
import io.github.lemnum.growth.application.model.Views.VaccinationStageGroup;
import io.github.lemnum.growth.application.model.Views.VaccinationSummary;
import io.github.lemnum.growth.application.model.Views.VaccinationTimeline;
import io.github.lemnum.growth.application.model.Views.VaccinationUpdateResult;
import io.github.lemnum.growth.application.model.Views.VaccinationWillCreate;
import io.github.lemnum.growth.application.model.Views.VaccineDiseaseRef;
import io.github.lemnum.growth.application.model.Views.VaccineDoseRow;
import io.github.lemnum.growth.application.model.Views.VaccineRow;
import io.github.lemnum.growth.application.model.Views.VaccineSchemeRow;
import io.github.lemnum.growth.application.port.VaccinationStore;
import io.github.lemnum.growth.common.domain.vaccination.VaccinationDose;
import io.github.lemnum.growth.common.domain.vaccination.VaccinationOrderPolicy;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Predicate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 疫苗接种：计划、记录、平移、移除，外加只读目录。
 *
 * <p><b>七条定得比较硬的规则：</b>
 * <ol>
 *   <li><b>计划日与逾期都是派生的，一条都不落库。</b>计划日 = {@code planned_on} 非空则用它，
 *       否则 {@code birthday + 月龄 + offset_days}；逾期 = 今天 &gt; 计划日 + 14 天。
 *       改生日、改计划日都会让它们变，存下来必然漂移（与生长记录"月龄不落库"同一条理由）。</li>
 *   <li><b>重复添加只做确认，不做拒绝。</b>换牌子继续打、两地各记一份、流感明年再打，
 *       都是真实需求。{@code 409/5021} 只是提醒，带 {@code confirm=true} 重发<b>必定成功</b>——
 *       它必须能被同一个请求解决，否则用户没有出路（设计稿 §3.9）。</li>
 *   <li><b>同组只看 {@code group_key}。</b>顺序约束、日期平移、整组删除都用它；
 *       拿 {@code scheme_id} 反推会让"第 2 组第 1 剂"永远卡在"第 1 组第 4 剂还没打"。</li>
 *   <li><b>顺序约束只在 {@link VaccinationOrderPolicy} 里实现一次。</b>这里的
 *       {@code canRecord}（列表标志）与写接口的校验调的是同一个方法——两处各写一份，
 *       必然出现"按钮亮着、点了报错"或"按钮灰着、接口能过"。</li>
 *   <li><b>手动添加的计划日 = max(按月龄算出的推荐日, 今天)。</b>给 10 月龄宝宝补加五联第 2–4 剂，
 *       第 2 剂按程序是 3 月龄——补一个过去的日期，它一进表就是"逾期 200 天"的红字。
 *       后续剂次再按 {@code min_interval_days} 顺推，不扎堆在今天。</li>
 *   <li><b>{@code skipped} 参与顺序校验，但不参与"下次接种"。</b>跳过 = 这一剂不打了，
 *       算"已处理"；不接种项在列表里默认隐藏，隐藏是<b>出参过滤</b>，写接口永远能按 id 操作到它。</li>
 *   <li><b>不做医学判断。</b>不给"建议接种 / 不建议接种"，不校验禁忌是否命中，
 *       不给某个品种设"首次几剂"的默认值。年龄相关的程序一律只写在目录文案里——
 *       编进代码的每一条都会过期，过期后系统会用错的剂次数指导家长（设计稿 D8）。</li>
 * </ol>
 */
@Service
public class VaccinationService {

    private static final Logger log = LoggerFactory.getLogger(VaccinationService.class);

    /** 与家庭改名、生长记录同一条日界线：容器里通常是 UTC，而"今天"是东八区的今天。 */
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    /**
     * 逾期宽限 14 天。
     *
     * <p>不是"过了推荐日就算逾期"：接种门诊排期、宝宝轻微感冒都会让一针晚几天，
     * 当天就标红会让整张表长期是红的，红字随即失去意义。
     */
    private static final int OVERDUE_GRACE_DAYS = 14;

    private static final int PLACE_MAX = 40;
    private static final int NOTE_MAX = 200;
    private static final int SKIP_REASON_MAX = 40;
    private static final int CUSTOM_NAME_MAX = 20;
    private static final int MAX_DOSE_NO = 20;

    private static final String DISCLAIMER = "接种程序仅供参考，请以接种门诊安排和接种证为准";

    private static final Set<String> STATUSES = Set.of("pending", "done", "skipped");

    /** 组序号的生成时间部分：用东八区，"今天加的第几组"要和用户看到的一致。 */
    private static final DateTimeFormatter GROUP_STAMP = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");

    /**
     * 阶段内排序：先剂次，再目录顺序，再添加时间。
     *
     * <p>后两级是为了让"同月龄的几种疫苗"顺序稳定：只按剂次排的话，两个剂次相同的品种
     * 会随 SQL 返回顺序漂移，用户每次下拉看到的顺序都不一样。
     */
    private static final Comparator<VaccinationRow> ROW_ORDER = Comparator
            .comparingInt(VaccinationRow::doseNo)
            .thenComparingInt(row -> row.vaccineSortNo() == null ? Integer.MAX_VALUE : row.vaccineSortNo())
            .thenComparingLong(VaccinationRow::createdAt)
            .thenComparing(row -> row.customName() == null ? "" : row.customName())
            .thenComparing(row -> row.vaccineName() == null ? "" : row.vaccineName());

    private final VaccinationStore store;
    private final FamilyService familyService;
    private final SensitiveWordGuard sensitiveWords;
    private final Clock clock;

    public VaccinationService(VaccinationStore store, FamilyService familyService,
                              SensitiveWordGuard sensitiveWords, Clock clock) {
        this.store = store;
        this.familyService = familyService;
        this.sensitiveWords = sensitiveWords;
        this.clock = clock;
    }

    // ------------------------------------------------------------------ 读

    /**
     * 接种表整页：概览 + 按阶段分组的时间轴。不分页——一个宝宝一生 ≤ 80 行。
     *
     * <p>{@code includeSkipped=false}（缺省）时 {@code skipped} 行不返回，
     * 但 {@code summary} 的四个计数<b>仍按全量算</b>：打开开关时"已接种 3/27"跳成"3/25"，
     * 用户会以为数据被改了，而实际上只是他把隐藏项显示出来了。
     */
    public VaccinationTimeline timeline(long userId, long familyId, long childId, boolean includeSkipped) {
        Context ctx = requireContext(userId, familyId, childId, false);
        List<VaccinationRow> rows = store.listByChild(childId);
        Snapshot snap = buildItems(rows, ctx.child().birthday(), ctx.canWrite());
        LocalDate today = today();

        VaccinationSummary summary = summaryOf(snap.items(), today, includeSkipped);

        // 阶段用 TreeMap 让"出生 / 1月龄 / 6月龄"自然升序；"其他"单拎出来放最后。
        // 不把 null 塞进 TreeMap 的键里：那要靠比较器兼容 null，一次改排序就会 NPE
        Map<Integer, List<VaccinationItem>> byStage = new TreeMap<>();
        List<VaccinationItem> other = new ArrayList<>();
        for (VaccinationItem item : snap.items()) {
            if (!includeSkipped && "skipped".equals(item.status())) {
                continue;
            }
            Integer ageMonth = snap.stageAgeMonths().get(item.id());
            if (ageMonth == null) {
                other.add(item);
            } else {
                byStage.computeIfAbsent(ageMonth, key -> new ArrayList<>()).add(item);
            }
        }

        List<VaccinationStageGroup> groups = new ArrayList<>();
        // 段内按"实际发生/计划发生的日子"升序。ROW_ORDER 是"剂次优先"，同一个月龄档里
        // 不同的苗（比如 2 月龄的五联、肺炎、轮状）会按目录 sort_no 排，日期就乱了。
        // 这里只补一层日期序；同一天保持原有相对顺序（List.sort 是稳定排序）。
        Comparator<VaccinationItem> byDay = Comparator.comparing(
                VaccinationService::stageDateKey, Comparator.nullsLast(Comparator.<String>naturalOrder()));
        byStage.values().forEach(items -> items.sort(byDay));
        other.sort(byDay);
        byStage.forEach((ageMonth, items) ->
                groups.add(new VaccinationStageGroup(stageLabel(ageMonth), ageMonth, items)));
        if (!other.isEmpty()) {
            groups.add(new VaccinationStageGroup(stageLabel(null), null, other));
        }

        return new VaccinationTimeline(childId, ctx.child().birthday(), today.toString(),
                includeSkipped, summary, groups);
    }

    /** 首页轻接口：只回概览。首页不该为一个入口卡拉全表（80 行里有 70 行是它不显示的）。 */
    public VaccinationSummary summary(long userId, long familyId, long childId) {
        Context ctx = requireContext(userId, familyId, childId, false);
        Snapshot snap = buildItems(store.listByChild(childId), ctx.child().birthday(), ctx.canWrite());
        // 首页那张卡显示"不接种 2"靠 hiddenSkipped，所以这里按"列表默认隐藏"口径算
        return summaryOf(snap.items(), today(), false);
    }

    /**
     * 疫苗库。
     *
     * <p>{@code category} 缺省 {@code optional}。传了无法识别的值就按原值过滤——结果是空列表，
     * 这比"静默回退到默认分类"诚实：前端拼错分类时，看到空列表会去查参数，
     * 而看到一整页数据只会以为筛选没生效。
     */
    public List<VaccinationCatalogItem> catalog(long userId, long familyId, long childId,
                                                String category, String keyword) {
        requireContext(userId, familyId, childId, false);
        String cat = category == null || category.isBlank() ? "optional" : category.trim();
        List<VaccineRow> vaccines = store.listVaccines(cat, trimToNull(keyword));
        if (vaccines.isEmpty()) {
            return List.of();
        }
        Map<Long, List<VaccineSchemeRow>> schemesByVaccine = new HashMap<>();
        for (VaccineSchemeRow scheme : store.listAllSchemes()) {
            schemesByVaccine.computeIfAbsent(scheme.vaccineId(), key -> new ArrayList<>()).add(scheme);
        }
        Map<Long, List<VaccineDoseRow>> dosesByScheme = new HashMap<>();
        for (VaccineDoseRow dose : store.listAllDoses()) {
            dosesByScheme.computeIfAbsent(dose.schemeId(), key -> new ArrayList<>()).add(dose);
        }
        List<VaccinationRow> rows = store.listByChild(childId);
        Map<String, Integer> groupIndex = groupIndexOf(rows);

        List<VaccinationCatalogItem> items = new ArrayList<>(vaccines.size());
        for (VaccineRow vaccine : vaccines) {
            List<VaccineSchemeRow> schemes = schemesByVaccine.getOrDefault(vaccine.id(), List.of());
            List<VaccineDoseRow> doses = dosesOf(schemes, dosesByScheme);
            // 剂量数与"是否全免费"取默认方案：疫苗库一行只能显示一个数，
            // 而多方案时（五联 a/b）两套剂次数其实一样，取默认方案不会误导
            VaccineSchemeRow primary = primaryScheme(schemes);
            List<VaccineDoseRow> primaryDoses = primary == null
                    ? List.of() : dosesByScheme.getOrDefault(primary.id(), List.of());
            int doseTotal = primaryDoses.stream().mapToInt(VaccineDoseRow::doseNo).max().orElse(0);
            boolean allFree = !doses.isEmpty() && doses.stream().allMatch(dose -> dose.isFree() == 1);

            List<VaccinationGroupDigest> groups = digests(rows, groupIndex,
                    row -> Objects.equals(row.vaccineId(), vaccine.id()));
            items.add(new VaccinationCatalogItem(vaccine.id(), vaccine.code(), vaccine.name(),
                    vaccine.category(), vaccine.autoAdd() == 1,
                    doseTotal, allFree, schemes.size(),
                    vaccine.priceText(), vaccine.preventDiseases(),
                    groups.size(), groups));
        }
        return items;
    }

    /** 疫苗详情。下架品种按"不存在"处理：它已经不在库里可选，给详情只会让人以为还能加。 */
    public VaccinationDetail detail(long userId, long familyId, long childId, long vaccineId) {
        requireContext(userId, familyId, childId, false);
        VaccineRow vaccine = store.findVaccine(vaccineId)
                .orElseThrow(VaccinationService::vaccineGone);
        if (!"active".equals(vaccine.status())) {
            throw vaccineGone();
        }

        List<VaccineSchemeRow> schemes = store.listSchemes(vaccineId);
        Map<Long, List<VaccineDoseRow>> dosesByScheme = new HashMap<>();
        for (VaccineDoseRow dose : store.listAllDoses()) {
            dosesByScheme.computeIfAbsent(dose.schemeId(), key -> new ArrayList<>()).add(dose);
        }
        List<VaccinationRow> rows = store.listByChild(childId);
        Map<String, Integer> groupIndex = groupIndexOf(rows);

        List<VaccinationSchemeView> schemeViews = new ArrayList<>(schemes.size());
        for (VaccineSchemeRow scheme : schemes) {
            List<VaccineDoseRow> doses = dosesByScheme.getOrDefault(scheme.id(), List.of());
            List<VaccinationDoseView> doseViews = doses.stream()
                    .map(dose -> new VaccinationDoseView(dose.doseNo(), dose.ageMonth(),
                            dose.isFree() == 1, dose.note()))
                    .toList();
            List<VaccinationGroupDigest> groups = digests(rows, groupIndex,
                    row -> Objects.equals(row.vaccineId(), vaccine.id())
                            && Objects.equals(row.schemeId(), scheme.id()));
            schemeViews.add(new VaccinationSchemeView(scheme.id(), scheme.name(), scheme.descText(),
                    scheme.startMonth(), scheme.isDefault() == 1, scheme.autoAdd() == 1,
                    doseViews, groups.size(), groups));
        }

        List<VaccineDoseRow> dosesOfVaccine = dosesOf(schemes, dosesByScheme);
        boolean allFree = !dosesOfVaccine.isEmpty()
                && dosesOfVaccine.stream().allMatch(dose -> dose.isFree() == 1);

        // 可预防疾病：独立成表后每病一行、可点进疾病介绍页；下架病种不展示
        List<VaccineDiseaseRef> diseases = store.listDiseasesOfVaccine(vaccineId).stream()
                .filter(disease -> "active".equals(disease.status()))
                .map(disease -> new VaccineDiseaseRef(disease.id(), disease.name()))
                .toList();

        return new VaccinationDetail(vaccine.id(), vaccine.code(), vaccine.name(),
                vaccine.category(), vaccine.autoAdd() == 1, allFree,
                vaccine.preventDiseases(), vaccine.targetGroup(), vaccine.routeText(),
                vaccine.priceText(), vaccine.introText(), vaccine.contraText(),
                vaccine.contraindicationText(), vaccine.cautionText(),
                vaccine.adverseReactionText(), vaccine.catchupText(),
                vaccine.sourceNote(), diseases, schemeViews, DISCLAIMER);
    }

    /**
     * 疾病介绍页（从疫苗详情的「预防疾病」行点进来）。
     *
     * <p>返回疾病正文 + 可预防本病的在架疫苗列表（带宝宝已有的组数，点回疫苗详情）。
     * 下架疾病按"不存在"处理：它已经不在库里可跳转，给正文只会让人以为还能从别处进来。
     */
    public VaccinationDiseaseDetail diseaseDetail(long userId, long familyId, long childId,
                                                  long diseaseId) {
        requireContext(userId, familyId, childId, false);
        DiseaseRow disease = store.findDisease(diseaseId).orElseThrow(VaccinationService::diseaseGone);
        if (!"active".equals(disease.status())) {
            throw diseaseGone();
        }
        List<VaccinationRow> rows = store.listByChild(childId);
        Map<String, Integer> groupIndex = groupIndexOf(rows);
        List<DiseaseVaccineRef> vaccines = new ArrayList<>();
        for (VaccineRow vaccine : store.listVaccinesOfDisease(diseaseId)) {
            if (!"active".equals(vaccine.status())) {
                continue;
            }
            List<VaccinationGroupDigest> groups = digests(rows, groupIndex,
                    row -> Objects.equals(row.vaccineId(), vaccine.id()));
            vaccines.add(new DiseaseVaccineRef(vaccine.id(), vaccine.code(), vaccine.name(),
                    vaccine.category(), !groups.isEmpty(), groups.size()));
        }
        return new VaccinationDiseaseDetail(disease.id(), disease.code(), disease.name(),
                disease.summary(), disease.introText(), disease.preventionText(),
                disease.sourceNote(), vaccines, DISCLAIMER);
    }

    // ------------------------------------------------------------------ 写

    /**
     * 添加目录疫苗。
     *
     * <p>{@code startDoseNo=k} 表示前 k−1 剂<b>根本不入计划</b>（宝宝在外院已经打过），
     * 等价于"已处理"，所以它不违反顺序约束。这里<b>不</b>顺手把第 k−1 剂标成已接种——
     * 那会造出一条没有日期、没有地点的假记录，导出接种证时变成空白接种史。
     *
     * <p>重复添加：{@code confirm=false} 且该品种已有组 → {@code 409/5021} + 冲突清单；
     * {@code confirm=true} → 不做任何重复校验，直接写，生成新组。
     */
    @Transactional
    public VaccinationAdded addVaccine(long userId, long familyId, long childId, AddVaccineCommand cmd) {
        Context ctx = requireEditor(userId, familyId, childId);
        VaccineRow vaccine = store.findVaccine(cmd.vaccineId()).orElseThrow(VaccinationService::vaccineGone);
        if (!"active".equals(vaccine.status())) {
            throw vaccineGone();
        }

        List<VaccineSchemeRow> schemes = store.listSchemes(vaccine.id());
        VaccineSchemeRow scheme = pickScheme(schemes, cmd.schemeId());
        List<VaccineDoseRow> doses = store.listDoses(scheme.id());
        if (doses.isEmpty()) {
            throw BizException.badRequest(1052, "这个接种方案还没有录入剂次，暂时不能添加");
        }

        int total = doses.size();
        int start = cmd.startDoseNo() == null ? 1 : cmd.startDoseNo();
        if (start < 1 || start > total) {
            throw BizException.badRequest(1052, "起始剂次超出范围（1–" + total + "）");
        }
        int maxCount = total - start + 1;
        int count = cmd.doseCount() == null ? maxCount : cmd.doseCount();
        if (count < 1 || count > maxCount) {
            throw BizException.badRequest(1056, "这一次最多只能加 " + maxCount + " 剂");
        }

        List<VaccinationRow> rows = store.listByChild(childId);
        Map<String, Integer> groupIndex = groupIndexOf(rows);
        List<VaccinationGroupDigest> duplicates = digests(rows, groupIndex,
                row -> Objects.equals(row.vaccineId(), vaccine.id()));
        if (!cmd.confirm() && !duplicates.isEmpty()) {
            // 提醒，不是拒绝：同一个请求加 confirm=true 重发必定成功
            throw BizException.conflict(5021,
                    vaccine.name() + "已经在接种表里了，仍要再加一组吗？",
                    new VaccinationDuplicateAlert(duplicates, new VaccinationWillCreate(start, count)));
        }

        LocalDate explicitFirst = cmd.plannedOn() == null
                ? null : requirePlanDate(cmd.plannedOn(), ctx.child().birthday());
        List<String> dates = planDates(doses, start, count, ctx.child().birthday(), today(), explicitFirst);

        String groupKey = newGroupKey("grp_" + scheme.id());
        String groupTitle = vaccine.name() + " " + doseRangeLabel(start, count, total);
        long now = clock.millis();
        for (int i = 0; i < count; i++) {
            store.create(new VaccinationStore.NewItem(familyId, childId, "manual", groupKey, groupTitle,
                    vaccine.id(), scheme.id(), null, start + i, null, dates.get(i), 0, userId, now));
        }
        log.info("疫苗接种计划添加 familyId={} childId={} vaccine={} groupKey={} doses={}..{} by={}",
                familyId, childId, vaccine.code(), groupKey, start, start + count - 1, userId);

        Snapshot after = buildItems(store.listByChild(childId), ctx.child().birthday(), true);
        List<VaccinationItem> created = after.items().stream()
                .filter(item -> item.groupKey().equals(groupKey))
                .toList();
        int index = after.items().stream()
                .filter(item -> item.groupKey().equals(groupKey))
                .mapToInt(VaccinationItem::groupIndex)
                .findFirst()
                .orElse(1);
        return new VaccinationAdded(groupKey, index, created, start - 1);
    }

    /**
     * 添加自定义疫苗：目录里没有的品种，靠名称 + 剂次自描述。
     *
     * <p><b>一次添加 = 一组</b>：新客户端把「名称 + 共几剂 + 每剂计划日」整份提交，
     * 同一组的每一剂共用同一个 {@code group_key}，顺序约束 / 日期平移 / 整组删除 / 详情页
     * 「本组计划」都按它走。旧客户端只传单剂的 {@code doseNo/doseTotal/plannedOn} 时，
     * 仍然按原样只写一行、自成一组（兼容老版本，不再作为新交互的推荐路径）。
     *
     * <p><b>同名不拦</b>（{@code scheme_id} 为 NULL，唯一索引对它天然不生效）：
     * 两针不同牌子是真实的。纠正手段是删掉那一组，而不是让系统拦住并且不说清原因。
     *
     * <p>新式的整份提交不再校验"顺序"，因为整组一次写全；单剂旧路径仍不校验（前几剂可能还没加进来）。
     */
    @Transactional
    public VaccinationAdded addCustom(long userId, long familyId, long childId, AddCustomCommand cmd) {
        Context ctx = requireEditor(userId, familyId, childId);
        String name = normalizeCustomName(cmd.name());
        List<CustomRow> rows = normalizeCustomDoses(cmd, ctx.child().birthday());
        boolean multiPlan = cmd.doses() != null && !cmd.doses().isEmpty();

        List<VaccinationRow> existing = store.listByChild(childId);
        Map<String, Integer> groupIndex = groupIndexOf(existing);
        List<VaccinationGroupDigest> duplicates = digests(existing, groupIndex,
                row -> normalizeNameForKey(row.customName()).equals(normalizeNameForKey(name)));
        if (!cmd.confirm() && !duplicates.isEmpty()) {
            throw BizException.conflict(5021,
                    name + "已经在接种表里了，仍要再加一组吗？",
                    new VaccinationDuplicateAlert(duplicates,
                            new VaccinationWillCreate(rows.get(0).doseNo(), rows.size())));
        }

        String groupKey = newGroupKey("grp_c");
        String groupTitle = multiPlan
                ? name + " " + doseRangeLabel(1, rows.size(), rows.size())
                : name + " " + (rows.get(0).doseTotal() == null
                        ? "第" + rows.get(0).doseNo() + "剂"
                        : "第" + rows.get(0).doseNo() + "/" + rows.get(0).doseTotal() + "剂");
        long now = clock.millis();
        for (CustomRow row : rows) {
            store.create(new VaccinationStore.NewItem(familyId, childId, "custom", groupKey, groupTitle,
                    null, null, name, row.doseNo(), row.doseTotal(),
                    row.plannedOn(), 0, userId, now));
        }
        log.info("自定义疫苗添加 familyId={} childId={} name={} doses={} groupKey={} by={}",
                familyId, childId, name, rows.size(), groupKey, userId);

        Snapshot after = buildItems(store.listByChild(childId), ctx.child().birthday(), true);
        List<VaccinationItem> created = after.items().stream()
                .filter(item -> item.groupKey().equals(groupKey))
                .toList();
        int index = created.isEmpty() ? 1 : created.get(0).groupIndex();
        return new VaccinationAdded(groupKey, index, created, 0);
    }

    /**
     * 把自定义疫苗入参整理成一组行（按剂次升序）。
     *
     * <p>新式 {@code doses}：必须从第 1 剂起连续、不重复、不超过上限；每剂计划日可空。
     * 旧式单剂：只产出一行，{@code doseTotal} 原样保留（可能是 {@code 第2/3剂} 这种自描述）。
     */
    private List<CustomRow> normalizeCustomDoses(AddCustomCommand cmd, String birthday) {
        if (cmd.doses() != null && !cmd.doses().isEmpty()) {
            List<CustomDose> raw = cmd.doses();
            int total = raw.size();
            if (total > MAX_DOSE_NO) {
                throw BizException.badRequest(1055, "最多 " + MAX_DOSE_NO + " 剂");
            }
            boolean[] seen = new boolean[total + 1];
            List<CustomRow> rows = new ArrayList<>(total);
            for (CustomDose dose : raw) {
                if (dose == null || dose.doseNo() == null) {
                    throw BizException.badRequest(1055, "每一剂都需要剂次序号");
                }
                int no = dose.doseNo();
                if (no < 1 || no > total || seen[no]) {
                    throw BizException.badRequest(1055, "剂次需从第 1 剂起连续排列，且不能重复");
                }
                seen[no] = true;
                String planned = dose.plannedOn() == null || dose.plannedOn().isBlank()
                        ? null : requirePlanDate(dose.plannedOn(), birthday).toString();
                rows.add(new CustomRow(no, total, planned));
            }
            rows.sort(Comparator.comparingInt(CustomRow::doseNo));
            return rows;
        }
        int doseNo = requireDoseNo(cmd.doseNo());
        Integer doseTotal = cmd.doseTotal();
        if (doseTotal != null && (doseTotal < doseNo || doseTotal > MAX_DOSE_NO)) {
            throw BizException.badRequest(1055, "总剂次不能小于剂次序号，且最多 " + MAX_DOSE_NO + " 剂");
        }
        String planned = cmd.plannedOn() == null
                ? null : requirePlanDate(cmd.plannedOn(), birthday).toString();
        return List.of(new CustomRow(doseNo, doseTotal, planned));
    }

    /** 规范化后的一行自定义剂次。{@code doseTotal} 为 null 仅出现在旧式单剂未填总剂次时。 */
    private record CustomRow(int doseNo, Integer doseTotal, String plannedOn) {
    }

    /**
     * 状态机：记录 / 修改 / 撤销 / 平移 / 跳过 / 取消跳过。
     *
     * <p>{@code status} 三态<b>显式传</b>，服务端不猜"传了接种日就自动置 done"——
     * 猜错的代价是把一条计划写成既成事实，而事实是编不回来的。
     *
     * <p>平移只在 {@code pending → pending} 且给了新计划日时发生：同组、剂次更大、
     * 状态为 {@code pending} 的行按<b>相同天数</b>前后挪动；{@code done}/{@code skipped} 一律不动
     * ——那是既成事实。两条 UPDATE 必须同一事务，否则会出现"前面推了、后面没推"，
     * 而用户看不出是哪一半没成。
     */
    @Transactional
    public VaccinationUpdateResult update(long userId, long familyId, long childId, long itemId,
                                          UpdateCommand cmd) {
        Context ctx = requireEditor(userId, familyId, childId);
        String target = cmd.status();
        if (target == null || !STATUSES.contains(target)) {
            throw BizException.badRequest(1054, "状态只能是 pending、done 或 skipped");
        }
        VaccinationRow row = store.find(familyId, childId, itemId)
                .orElseThrow(VaccinationService::itemMissing);
        String from = row.status();
        long now = clock.millis();

        if ("done".equals(target)) {
            if ("pending".equals(from) || "skipped".equals(from) || "done".equals(from)) {
                // 顺序校验读的是"提交那一刻"的同组状态，含 skipped（跳过算已处理）
                List<VaccinationRow> group = store.listByGroup(familyId, childId, row.groupKey());
                requirePrefixClear(group, row);
                LocalDate vaccinatedOn = requireVaccinatedDate(cmd.vaccinatedOn(), ctx.child().birthday());
                String place = text(cmd.place(), PLACE_MAX, "接种地点");
                String note = text(cmd.note(), NOTE_MAX, "备注");
                if (!store.markDone(familyId, childId, itemId, from,
                        vaccinatedOn.toString(), place, note, userId, now)) {
                    throw statusChanged();
                }
                log.info("疫苗接种记录 familyId={} childId={} itemId={} {}->done on={} by={}",
                        familyId, childId, itemId, from, vaccinatedOn, userId);
                return result(familyId, childId, itemId, ctx.child().birthday(), List.of());
            }
            throw BizException.badRequest(1054, "这一剂的状态不支持标记为已接种");
        }

        if ("pending".equals(target)) {
            if ("done".equals(from)) {
                List<VaccinationRow> group = store.listByGroup(familyId, childId, row.groupKey());
                requireNothingDoneAfter(group, row);
                if (!store.undoDone(familyId, childId, itemId, now)) {
                    throw statusChanged();
                }
                log.info("疫苗接种撤销 familyId={} childId={} itemId={} by={}", familyId, childId, itemId, userId);
                return result(familyId, childId, itemId, ctx.child().birthday(), List.of());
            }
            if ("skipped".equals(from)) {
                // 取消不接种：同样要看后面有没有已接种的剂次。
                //
                // 设计稿原先把这一格写成"无约束"，但那会造出"第 1 剂未接种、第 2 剂已接种"的倒挂
                // ——恰好破坏本模块唯一的不变量。而且它没有真实用途：如果用户的意思是
                // "这针其实打了"，skipped → done 一步就能到；绕过 pending 只是把表弄脏。
                List<VaccinationRow> group = store.listByGroup(familyId, childId, row.groupKey());
                requireNothingDoneAfter(group, row);
                if (!store.unskip(familyId, childId, itemId, now)) {
                    throw statusChanged();
                }
                return result(familyId, childId, itemId, ctx.child().birthday(), List.of());
            }
            return shift(userId, familyId, childId, row, ctx.child().birthday(), cmd, now);
        }

        // target = skipped
        if ("done".equals(from)) {
            throw BizException.badRequest(1054, "已接种的剂次请先撤销接种记录，再标记为不接种");
        }
        if (!"pending".equals(from)) {
            // pending→skipped 之外只剩 skipped→skipped：已经是不接种，重复提交按成功返回，
            // 不报 5022（用户只是又点了一次，没有语义冲突）
            return result(familyId, childId, itemId, ctx.child().birthday(), List.of());
        }
        String reason = text(cmd.skipReason(), SKIP_REASON_MAX, "不接种原因");
        if (!store.markSkipped(familyId, childId, itemId, reason, now)) {
            throw statusChanged();
        }
        log.info("疫苗接种标记不接种 familyId={} childId={} itemId={} by={}", familyId, childId, itemId, userId);
        return result(familyId, childId, itemId, ctx.child().birthday(), List.of());
    }

    /**
     * 单条移除。
     *
     * <p>{@code auto} 单条<b>永不可移除</b>：删掉"乙肝第 2 剂"会留下"第 1、3 剂在、第 2 剂不在"
     * 的空洞，用户既看不出缺了什么，也没法补（再添加一次会变成第 2 组，更乱）。
     * 整组删是允许的——那是一个完整意图，而且能从疫苗库加回来（给 400/1054 的文案里说清）。
     */
    public VaccinationRemoved removeItem(long userId, long familyId, long childId, long itemId) {
        requireEditor(userId, familyId, childId);
        VaccinationRow row = store.find(familyId, childId, itemId)
                .orElseThrow(VaccinationService::itemMissing);
        if ("auto".equals(row.source())) {
            throw BizException.badRequest(1054, "免疫规划疫苗不能单条移除，可以整组移除或标记为不接种");
        }
        if ("done".equals(row.status())) {
            throw BizException.badRequest(1054, "这一剂已接种，请先撤销接种记录");
        }
        List<VaccinationRow> group = store.listByGroup(familyId, childId, row.groupKey());
        boolean doneAfter = group.stream()
                .anyMatch(other -> other.doseNo() > row.doseNo() && "done".equals(other.status()));
        if (doneAfter) {
            throw BizException.badRequest(1054, "后续剂次已接种，不能移除这一剂");
        }
        if (!store.softDelete(familyId, childId, itemId, userId, clock.millis())) {
            throw itemMissing();
        }
        log.info("疫苗接种移除单条 familyId={} childId={} itemId={} by={}", familyId, childId, itemId, userId);
        return new VaccinationRemoved(1, List.of(row.doseNo()), 0);
    }

    /**
     * 整组移除。
     *
     * <p>组内有任何 {@code done} 就拒（{@code 400/1059}）：删掉已接种的记录会让接种史凭空少一针，
     * 而接种证上是有那一条的。要先撤销再删，两步都留痕。
     */
    public VaccinationRemoved removeGroup(long userId, long familyId, long childId, String groupKey) {
        requireEditor(userId, familyId, childId);
        List<VaccinationRow> group = store.listByGroup(familyId, childId, groupKey);
        if (group.isEmpty()) {
            throw BizException.notFound(4011, "这一组不存在或已被移除");
        }
        group.stream()
                .filter(row -> "done".equals(row.status()))
                .min(Comparator.comparingInt(VaccinationRow::doseNo))
                .ifPresent(done -> {
                    throw BizException.badRequest(1059,
                            "这组里有已接种的剂次（第 " + done.doseNo() + " 剂），请先撤销接种记录");
                });
        int deleted = store.softDeleteGroup(familyId, childId, groupKey, userId, clock.millis());
        int skipped = (int) group.stream().filter(row -> "skipped".equals(row.status())).count();
        List<Integer> doses = group.stream().map(VaccinationRow::doseNo).sorted().toList();
        log.info("疫苗接种移除整组 familyId={} childId={} groupKey={} rows={} by={}",
                familyId, childId, groupKey, deleted, userId);
        return new VaccinationRemoved(deleted, doses, skipped);
    }

    // ------------------------------------------------------------------ 平移

    /**
     * 改本剂计划日，并按相同天数顺延同组后续未接种剂次。
     *
     * <p>平移量的定义是 {@code 新计划日 − 当前计划日}，<b>不是</b>"把后面每一剂都设成新日期"：
     * 后者会把原本间隔 1 个月的三剂压到同一天，而那正是家长最不想要的结果。
     *
     * <p>本剂自己也要按"绝对日期 / 偏移量"二选一落库，与后续剂次同一套规则：
     * 把偏移量行强行改成绝对日期，它就不再跟随生日了（改生日时它会留在原地）。
     */
    private VaccinationUpdateResult shift(long userId, long familyId, long childId, VaccinationRow row,
                                          String birthday, UpdateCommand cmd, long now) {
        if (cmd.plannedOn() == null || cmd.plannedOn().isBlank()) {
            throw BizException.badRequest(1047, "调整计划日期时，计划日期不能为空");
        }
        LocalDate newDate = requirePlanDate(cmd.plannedOn(), birthday);
        LocalDate current = plannedOnOf(row, parseDateOrNull(birthday));
        if (current == null) {
            // 原来"未安排"（自定义疫苗可以没定日子）：这次直接定下来，没有差值可算，也就没有后续可推
            if (!store.updatePlan(familyId, childId, row.id(), newDate.toString(), 0, now)) {
                throw statusChanged();
            }
            return result(familyId, childId, row.id(), birthday, List.of());
        }

        int diff = (int) ChronoUnit.DAYS.between(current, newDate);
        if (diff == 0) {
            // 日期没变：直接返回，不扫后续。扫了也会得到"挪 0 天"，只是白跑 N 条 UPDATE
            return result(familyId, childId, row.id(), birthday, List.of());
        }

        applyDelta(familyId, childId, row, diff, now);

        List<VaccinationShiftedItem> shifted = new ArrayList<>();
        if (cmd.shiftFollowing()) {
            List<VaccinationRow> group = store.listByGroup(familyId, childId, row.groupKey());
            for (VaccinationRow follower : group) {
                if (follower.doseNo() <= row.doseNo() || !"pending".equals(follower.status())) {
                    continue;
                }
                LocalDate planned = plannedOnOf(follower, parseDateOrNull(birthday));
                if (planned == null) {
                    // 没有计划日的行没有"挪"的概念，跳过而不是给它编一个日期
                    continue;
                }
                applyDelta(familyId, childId, follower, diff, now);
                shifted.add(new VaccinationShiftedItem(follower.id(), planned.plusDays(diff).toString()));
            }
        }
        log.info("疫苗计划平移 familyId={} childId={} itemId={} diff={}d shifted={} by={}",
                familyId, childId, row.id(), diff, shifted.size(), userId);
        return result(familyId, childId, row.id(), birthday, shifted);
    }

    /**
     * 把某一剂的计划日挪 {@code diff} 天。
     *
     * <p>判据只有一条：这行的计划日是<b>绝对日期</b>（{@code planned_on} 非空）还是
     * <b>跟着生日走的偏移量</b>（为空）。不按 {@code source} 分、不按品种分——
     * 按来源分会出现"手动加的那一剂永远不跟随生日"这种没人能解释的行为。
     */
    private void applyDelta(long familyId, long childId, VaccinationRow row, int diff, long now) {
        if (row.plannedOn() != null) {
            LocalDate current = parseDateOrNull(row.plannedOn());
            if (current == null) {
                return;
            }
            store.updatePlan(familyId, childId, row.id(), current.plusDays(diff).toString(),
                    row.offsetDays(), now);
        } else {
            store.shiftOffset(familyId, childId, row.id(), diff, now);
        }
    }

    // ------------------------------------------------------------------ 装配

    /**
     * 把库内行装配成对外的 item，并算出全部派生值。
     *
     * <p>一次装配要回答四个跨行问题（同组前缀、后面有没有 done、组内有没有 done、第几组），
     * 所以先按 {@code group_key} 分桶再逐行算——不是每行都去扫全表。
     */
    private Snapshot buildItems(List<VaccinationRow> rows, String birthday, boolean canWrite) {
        LocalDate born = parseDateOrNull(birthday);
        LocalDate today = today();

        Map<String, List<VaccinationRow>> byGroup = new HashMap<>();
        for (VaccinationRow row : rows) {
            byGroup.computeIfAbsent(row.groupKey(), key -> new ArrayList<>()).add(row);
        }
        Map<String, Integer> groupIndex = groupIndexOf(rows);
        Map<String, Boolean> groupHasDone = new HashMap<>();
        for (Map.Entry<String, List<VaccinationRow>> entry : byGroup.entrySet()) {
            groupHasDone.put(entry.getKey(),
                    entry.getValue().stream().anyMatch(row -> "done".equals(row.status())));
        }

        List<VaccinationRow> sorted = rows.stream().sorted(ROW_ORDER).toList();
        List<VaccinationItem> items = new ArrayList<>(sorted.size());
        Map<Long, Integer> stageAgeMonths = new HashMap<>(sorted.size());

        for (VaccinationRow row : sorted) {
            List<VaccinationRow> group = byGroup.getOrDefault(row.groupKey(), List.of());
            LocalDate plannedOn = plannedOnOf(row, born);
            Integer ageMonth = stageAgeMonthOf(row, born, plannedOn);
            stageAgeMonths.put(row.id(), ageMonth);

            Integer total = doseTotalOf(row);
            boolean pending = "pending".equals(row.status());
            boolean done = "done".equals(row.status());
            List<VaccinationDose> doseStates = doseStatesOf(group);
            boolean prefixClear = VaccinationOrderPolicy.prefixClear(doseStates, row.doseNo());
            boolean nothingDoneAfter = VaccinationOrderPolicy.nothingDoneAfter(doseStates, row.doseNo());
            boolean hasDone = groupHasDone.getOrDefault(row.groupKey(), false);
            boolean custom = "custom".equals(row.source());

            boolean overdue = pending && plannedOn != null
                    && today.isAfter(plannedOn.plusDays(OVERDUE_GRACE_DAYS));
            int overdueDays = overdue ? (int) ChronoUnit.DAYS.between(plannedOn, today) : 0;

            items.add(new VaccinationItem(row.id(), row.source(),
                    row.groupKey(), row.groupTitle(), groupIndex.getOrDefault(row.groupKey(), 1),
                    row.vaccineId(), row.vaccineCode(), titleOf(row), row.customName(), row.category(),
                    row.schemeId(), row.schemeName(),
                    row.doseNo(), total, doseLabel(row.doseNo(), total),
                    row.doseIsFree() == null ? null : row.doseIsFree() == 1,
                    plannedOn == null ? null : plannedOn.toString(), row.offsetDays(),
                    row.status(), overdue, overdueDays,
                    row.vaccinatedOn(), row.place(), row.note(), row.skipReason(),
                    row.recordedByName(), row.createdAt(),
                    canWrite && pending && prefixClear,
                    canWrite && done && nothingDoneAfter,
                    canWrite && pending,
                    canWrite && !done && !"auto".equals(row.source()),
                    canWrite && !hasDone,
                    canWrite && pending));
        }
        return new Snapshot(items, stageAgeMonths);
    }

    private VaccinationSummary summaryOf(List<VaccinationItem> items, LocalDate today, boolean includeSkipped) {
        int done = 0;
        int pending = 0;
        int skipped = 0;
        int overdue = 0;
        for (VaccinationItem item : items) {
            switch (item.status()) {
                case "done" -> done++;
                case "skipped" -> skipped++;
                default -> pending++;
            }
            if (item.overdue()) {
                overdue++;
            }
        }
        return new VaccinationSummary(items.size(), done, pending, skipped,
                includeSkipped ? 0 : skipped, overdue, pickNext(items, today));
    }

    /**
     * "下次接种"：只在 {@code pending} 里挑，且优先挑今天之后最近的一剂。
     *
     * <p>全表都逾期时退回挑最早的那一剂——否则首页会写"暂无下次接种"，而实际上有三针该补，
     * 那是把"该做的事"从界面上抹掉了。
     */
    private VaccinationNext pickNext(List<VaccinationItem> items, LocalDate today) {
        VaccinationItem upcoming = null;
        LocalDate upcomingDate = null;
        VaccinationItem earliest = null;
        LocalDate earliestDate = null;
        for (VaccinationItem item : items) {
            if (!"pending".equals(item.status()) || item.plannedOn() == null) {
                continue;
            }
            LocalDate planned = parseDateOrNull(item.plannedOn());
            if (planned == null) {
                continue;
            }
            if (earliestDate == null || planned.isBefore(earliestDate)) {
                earliest = item;
                earliestDate = planned;
            }
            if (planned.isBefore(today)) {
                continue;
            }
            if (upcomingDate == null || planned.isBefore(upcomingDate)) {
                upcoming = item;
                upcomingDate = planned;
            }
        }
        VaccinationItem chosen = upcoming != null ? upcoming : earliest;
        LocalDate date = upcoming != null ? upcomingDate : earliestDate;
        if (chosen == null || date == null) {
            return null;
        }
        return new VaccinationNext(chosen.id(), titleOf(chosen), chosen.doseLabel(),
                date.toString(), (int) ChronoUnit.DAYS.between(today, date));
    }

    private VaccinationUpdateResult result(long familyId, long childId, long itemId, String birthday,
                                           List<VaccinationShiftedItem> shifted) {
        Snapshot after = buildItems(store.listByChild(childId), birthday, true);
        VaccinationItem item = after.items().stream()
                .filter(candidate -> candidate.id() == itemId)
                .findFirst()
                .orElseThrow(VaccinationService::itemMissing);
        return new VaccinationUpdateResult(item, shifted.size(), shifted);
    }

    private record Snapshot(List<VaccinationItem> items, Map<Long, Integer> stageAgeMonths) {
    }

    private record Context(ChildView child, boolean canWrite) {
    }

    // ------------------------------------------------------------------ 派生值

    /**
     * 计划日：{@code planned_on} 非空用它，否则 {@code birthday + 月龄 + offset_days}，
     * 都没有 → null（"未安排"，不进"下次接种"也不进逾期统计）。
     */
    private static LocalDate plannedOnOf(VaccinationRow row, LocalDate birthday) {
        if (row.plannedOn() != null) {
            return parseDateOrNull(row.plannedOn());
        }
        if (birthday == null || row.doseAgeMonth() == null) {
            return null;
        }
        return birthday.plusMonths(row.doseAgeMonth()).plusDays(row.offsetDays());
    }

    /**
     * 阶段月龄：<b>按宝宝的实际年龄归段</b>，不按目录预置的剂次月龄。
     *
     * <p>判据顺序：已接种取接种日，未接种取计划日；两个日期都没有（自定义疫苗没填日子）
     * 才退回目录的剂次月龄，再没有就归"其他"。
     *
     * <p><b>为什么不能反过来用 {@code vaccine_dose.age_month} 优先。</b>目录里的月龄是
     * "这个品种在通用程序里排在第几个月龄档"，是说明性数据，各省门诊的实际排针会不一样：
     * 水痘第 2 剂全国程序写在 48 月龄，浙江门诊把它和 3 周岁那针 A+C 排在同一天。两个日期
     * 都是 2027-08-12，界面却因为一个读目录 48、一个读目录 36 而显示成"3周岁 / 4周岁"两段，
     * 看上去像数据错了。计划跟宝宝走，段就该跟着同一个日子算。
     *
     * <p>副作用（可接受）：同一剂次若被顺延过，段会跟着顺延后的日子走；这正是"跟宝宝走"的意思。
     */
    private static Integer stageAgeMonthOf(VaccinationRow row, LocalDate birthday, LocalDate plannedOn) {
        if (birthday == null) {
            return row.doseAgeMonth();
        }
        LocalDate vaccinatedOn = parseDateOrNull(row.vaccinatedOn());
        LocalDate on = vaccinatedOn != null ? vaccinatedOn : plannedOn;
        if (on == null) {
            return row.doseAgeMonth();
        }
        long months = ChronoUnit.MONTHS.between(birthday, on);
        return months < 0 ? 0 : (int) months;
    }

    /**
     * 段内排序键：实际发生/计划发生的日子。用 {@code 'YYYY-MM-DD'} 字符串直接比——
     * 定长 ISO 日期的字典序就是时间序，不必再解析成 {@link LocalDate}。
     */
    private static String stageDateKey(VaccinationItem item) {
        if ("done".equals(item.status()) && item.vaccinatedOn() != null) {
            return item.vaccinatedOn();
        }
        return item.plannedOn();
    }

    /** 阶段文案：0 → 出生，<24 → n月龄，整年 → n周岁，其余 → n岁m月。 */
    private static String stageLabel(Integer ageMonth) {
        if (ageMonth == null) {
            return "其他";
        }
        if (ageMonth == 0) {
            return "出生";
        }
        if (ageMonth < 24) {
            return ageMonth + "月龄";
        }
        if (ageMonth % 12 == 0) {
            return (ageMonth / 12) + "周岁";
        }
        return (ageMonth / 12) + "岁" + (ageMonth % 12) + "月";
    }

    /**
     * 剂次总数：自定义项用自己的 {@code dose_total}，目录项用方案剂次数。
     *
     * <p>顺序不能反：自定义项的 {@code scheme_dose_total} 是 0（子查询没匹配到），
     * 先看它就会把"第2/3剂"显示成"第2剂"，用户看不出还差几针。
     */
    private static Integer doseTotalOf(VaccinationRow row) {
        if (row.doseTotal() != null) {
            return row.doseTotal();
        }
        Integer fromScheme = row.schemeDoseTotal();
        return fromScheme == null || fromScheme <= 0 ? null : fromScheme;
    }

    private static String doseLabel(int doseNo, Integer total) {
        return total == null ? "第" + doseNo + "剂" : "第" + doseNo + "/" + total + "剂";
    }

    /** 标题统一出口：目录项取疫苗名，自定义项取自定义名。前端不写 {@code a ? b : c}。 */
    private static String titleOf(VaccinationRow row) {
        return row.vaccineName() != null ? row.vaccineName() : row.customName();
    }

    private static String titleOf(VaccinationItem item) {
        return item.vaccineName() != null ? item.vaccineName() : item.customName();
    }

    /**
     * 组序号：同品种内第几组，按组的最早创建时间排。
     *
     * <p>品种的判定对自定义项用<b>归一后的名称</b>（去空格 + 小写）：家长把"某牌疫苗"
     * 和"某牌 疫苗"写两次，那其实是同一个品种的两组，给 1 和 2 比给 1 和 1 更接近事实。
     */
    private static Map<String, Integer> groupIndexOf(List<VaccinationRow> rows) {
        Map<String, String> productOfGroup = new HashMap<>();
        Map<String, Long> createdOfGroup = new HashMap<>();
        for (VaccinationRow row : rows) {
            productOfGroup.putIfAbsent(row.groupKey(), productKey(row));
            createdOfGroup.merge(row.groupKey(), row.createdAt(), Math::min);
        }
        Map<String, List<String>> groupsByProduct = new HashMap<>();
        for (Map.Entry<String, String> entry : productOfGroup.entrySet()) {
            groupsByProduct.computeIfAbsent(entry.getValue(), key -> new ArrayList<>()).add(entry.getKey());
        }
        Map<String, Integer> index = new HashMap<>();
        for (List<String> keys : groupsByProduct.values()) {
            keys.sort(Comparator
                    .comparingLong((String key) -> createdOfGroup.getOrDefault(key, 0L))
                    .thenComparing(key -> key));
            for (int i = 0; i < keys.size(); i++) {
                index.put(keys.get(i), i + 1);
            }
        }
        return index;
    }

    private static String productKey(VaccinationRow row) {
        return row.vaccineId() != null
                ? "v" + row.vaccineId()
                : "c" + normalizeNameForKey(row.customName());
    }

    private static String normalizeNameForKey(String name) {
        return name == null ? "" : name.replaceAll("\\s+", "").toLowerCase(Locale.ROOT);
    }

    private List<VaccinationGroupDigest> digests(List<VaccinationRow> rows,
                                                  Map<String, Integer> groupIndex,
                                                  Predicate<VaccinationRow> filter) {
        Map<String, List<VaccinationRow>> byGroup = new LinkedHashMap<>();
        for (VaccinationRow row : rows) {
            if (filter.test(row)) {
                byGroup.computeIfAbsent(row.groupKey(), key -> new ArrayList<>()).add(row);
            }
        }
        List<VaccinationGroupDigest> digests = new ArrayList<>(byGroup.size());
        for (Map.Entry<String, List<VaccinationRow>> entry : byGroup.entrySet()) {
            List<VaccinationRow> group = entry.getValue();
            int done = (int) group.stream().filter(row -> "done".equals(row.status())).count();
            int skipped = (int) group.stream().filter(row -> "skipped".equals(row.status())).count();
            int pending = group.size() - done - skipped;
            String title = group.stream()
                    .map(VaccinationRow::groupTitle)
                    .filter(Objects::nonNull)
                    .findFirst()
                    .orElse("");
            digests.add(new VaccinationGroupDigest(entry.getKey(),
                    groupIndex.getOrDefault(entry.getKey(), 1), title,
                    group.size(), done, pending, skipped));
        }
        digests.sort(Comparator.comparingInt(VaccinationGroupDigest::groupIndex));
        return digests;
    }

    // ------------------------------------------------------------------ 校验

    /**
     * 读路径鉴权：任意成员可读，冷静期与宝宝删除倒计时里也读得到。
     *
     * <p>"这阵子不让写"和"连看都不让看"是两件事：把记录藏起来，家人会以为数据被删了。
     */
    private Context requireContext(long userId, long familyId, long childId, boolean writable) {
        var member = familyService.requireMember(familyId, userId, writable);
        ChildView child = writable
                ? familyService.requireChildWritable(familyId, childId)
                : familyService.requireChild(familyId, childId);
        return new Context(child, familyService.switchAllows(familyId, member, "vaccine.edit"));
    }

    /** 写路径鉴权：顺序与发日记、记生长记录一致，不调换（同一个人在同一状态下报的码才是同一个）。 */
    private Context requireEditor(long userId, long familyId, long childId) {
        Context ctx = requireContext(userId, familyId, childId, true);
        if (!ctx.canWrite()) {
            throw BizException.forbidden(3007, "创建者已关闭编辑疫苗接种记录的权限");
        }
        return ctx;
    }

    private void requirePrefixClear(List<VaccinationRow> group, VaccinationRow row) {
        VaccinationDose gap = VaccinationOrderPolicy.firstGap(doseStatesOf(group), row.doseNo());
        if (gap != null) {
            VaccinationRow gapRow = rowByDoseNo(group, gap.getDoseNo());
            throw BizException.badRequest(1057,
                    "请先记录第 " + gapRow.doseNo() + " 剂的接种情况",
                    new VaccinationOrderBlock(new VaccinationGap(gapRow.id(), gapRow.doseNo(), titleOf(gapRow))));
        }
    }

    private void requireNothingDoneAfter(List<VaccinationRow> group, VaccinationRow row) {
        VaccinationDose later = VaccinationOrderPolicy.doneAfter(doseStatesOf(group), row.doseNo());
        if (later != null) {
            VaccinationRow laterRow = rowByDoseNo(group, later.getDoseNo());
            throw BizException.badRequest(1057,
                    "请先撤销第 " + laterRow.doseNo() + " 剂的接种记录",
                    new VaccinationOrderBlock(new VaccinationGap(laterRow.id(), laterRow.doseNo(), titleOf(laterRow))));
        }
    }

    /** 顺序约束只关心剂次号与状态：映射成领域层最小视图，不把整行持久化模型拖进领域层。 */
    private static List<VaccinationDose> doseStatesOf(List<VaccinationRow> group) {
        return group.stream().map(row -> new VaccinationDose(row.doseNo(), row.status())).toList();
    }

    /** 领域规则只报剂次号，回到应用层再找出对应的整行来组装错误详情（itemId / 标题）。 */
    private static VaccinationRow rowByDoseNo(List<VaccinationRow> group, int doseNo) {
        return group.stream().filter(row -> row.doseNo() == doseNo).findFirst()
                .orElseThrow(() -> new IllegalStateException("顺序约束指出的剂次不在同组行里：" + doseNo));
    }

    private VaccineSchemeRow pickScheme(List<VaccineSchemeRow> schemes, Long schemeId) {
        if (schemes.isEmpty()) {
            throw BizException.badRequest(1052, "这个疫苗还没有接种方案，暂时不能添加");
        }
        if (schemeId == null) {
            return primaryScheme(schemes);
        }
        return schemes.stream()
                .filter(scheme -> scheme.id() == schemeId)
                .findFirst()
                .orElseThrow(() -> BizException.badRequest(1052, "这个方案不属于该疫苗"));
    }

    private static VaccineSchemeRow primaryScheme(List<VaccineSchemeRow> schemes) {
        return schemes.stream()
                .filter(scheme -> scheme.isDefault() == 1)
                .findFirst()
                .orElseGet(() -> schemes.isEmpty() ? null : schemes.get(0));
    }

    private static List<VaccineDoseRow> dosesOf(List<VaccineSchemeRow> schemes,
                                                Map<Long, List<VaccineDoseRow>> dosesByScheme) {
        List<VaccineDoseRow> doses = new ArrayList<>();
        for (VaccineSchemeRow scheme : schemes) {
            doses.addAll(dosesByScheme.getOrDefault(scheme.id(), List.of()));
        }
        return doses;
    }

    /**
     * 逐剂算计划日。
     *
     * <p>第 1 剂 = {@code max(生日+月龄, 今天)}：按程序算出的推荐日已经过去时取今天，
     * 否则补一个过去的日期会让它<b>一进表就是逾期红字</b>。
     *
     * <p>第 k 剂 = {@code max(本剂月龄对应日, 前一剂 + min_interval_days)}：两个约束都要满足，
     * 且不让它们全挤在今天。间隔为空按 0 算——那是"没有建议间隔"，不是"同一天打两针"的许可，
     * 因为前一个约束仍然把月龄差算进去了。
     */
    private static List<String> planDates(List<VaccineDoseRow> doses, int start, int count,
                                          String birthday, LocalDate today, LocalDate explicitFirst) {
        LocalDate born = parseDateOrNull(birthday);
        List<String> dates = new ArrayList<>(count);
        LocalDate previous = null;
        for (int i = 0; i < count; i++) {
            VaccineDoseRow dose = doses.get(start - 1 + i);
            LocalDate base = born == null ? today : born.plusMonths(dose.ageMonth());
            LocalDate planned;
            if (previous == null) {
                planned = explicitFirst != null ? explicitFirst : laterOf(base, today);
            } else {
                int gap = dose.minIntervalDays() == null ? 0 : dose.minIntervalDays();
                planned = laterOf(base, previous.plusDays(gap));
            }
            dates.add(planned.toString());
            previous = planned;
        }
        return dates;
    }

    private static LocalDate laterOf(LocalDate a, LocalDate b) {
        return a.isAfter(b) ? a : b;
    }

    private String newGroupKey(String prefix) {
        String stamp = java.time.ZonedDateTime.now(clock.withZone(ZONE)).format(GROUP_STAMP);
        String salt = String.format("%04x", ThreadLocalRandom.current().nextInt(0x10000));
        return prefix + "_" + stamp + "_" + salt;
    }

    /**
     * 组标题里的剂次区间。包内可见：{@link VaccinationInitializer} 建档时写的是同一句文案，
     * 各拼一遍的话，"第1–3剂"与"第1-3剂"（连字符不同）迟早会同时出现在库里。
     *
     * <p>区间不重复分母（{@code 第2–4剂}）：分母已经在每行的 {@code doseLabel} 上，
     * 标题再写一遍会变成 {@code 第2–4/4剂}，"4/4"看着像个分数。
     */
    static String doseRangeLabel(int start, int count, int total) {
        int end = start + count - 1;
        return count == 1
                ? "第" + start + "/" + total + "剂"
                : "第" + start + "–" + end + "剂";
    }

    private String normalizeCustomName(String name) {
        String trimmed = name == null ? "" : name.trim();
        if (trimmed.isEmpty() || trimmed.length() > CUSTOM_NAME_MAX) {
            throw BizException.badRequest(1055, "疫苗名称需为 1–" + CUSTOM_NAME_MAX + " 个字");
        }
        // 与家庭名称、昵称共用一份词表：三处各写一遍的结局一定是改词时漏掉一处
        sensitiveWords.check(trimmed, 1055, "疫苗名称");
        return trimmed;
    }

    private static int requireDoseNo(Integer doseNo) {
        if (doseNo == null || doseNo < 1 || doseNo > MAX_DOSE_NO) {
            throw BizException.badRequest(1055, "剂次需在 1–" + MAX_DOSE_NO + " 之间");
        }
        return doseNo;
    }

    /**
     * 自由文本（地点 / 备注 / 不接种原因）：trim 后为空视为"清空"，给 {@code null}。
     *
     * <p>不把空串写库：空串会让"有没有填"永远为真，导出接种证时出现一行没有内容的地点和备注。
     */
    private static String text(String value, int max, String label) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        if (trimmed.length() > max) {
            throw BizException.badRequest(1053, label + "最多 " + max + " 个字");
        }
        return trimmed;
    }

    /** 计划日：不早于生日、不晚于一年以后。范围两端都要管，否则能排出"5 年后打"的计划。 */
    private LocalDate requirePlanDate(String text, String birthday) {
        LocalDate day = requireDate(text, "计划日期");
        if (day.isAfter(today().plusYears(1))) {
            throw BizException.badRequest(1047, "计划日期不能晚于一年以后");
        }
        LocalDate born = parseDateOrNull(birthday);
        if (born != null && day.isBefore(born)) {
            throw BizException.badRequest(1047, "计划日期不能早于宝宝的生日");
        }
        return day;
    }

    /** 接种日：不早于生日、不晚于今天。晚于今天等于记了一次还没发生的事。 */
    private LocalDate requireVaccinatedDate(String text, String birthday) {
        LocalDate day = requireDate(text, "接种日期");
        if (day.isAfter(today())) {
            throw BizException.badRequest(1047, "接种日期不能晚于今天");
        }
        LocalDate born = parseDateOrNull(birthday);
        if (born != null && day.isBefore(born)) {
            throw BizException.badRequest(1047, "接种日期不能早于宝宝的生日");
        }
        return day;
    }

    private static LocalDate requireDate(String text, String label) {
        String trimmed = text == null ? "" : text.trim();
        try {
            return LocalDate.parse(trimmed);
        } catch (DateTimeParseException ex) {
            throw BizException.badRequest(1047, label + "格式不对，应写成 2026-11-20 这样");
        }
    }

    /**
     * 解析可空日期：格式不对返回 {@code null} 而不是抛异常。
     *
     * <p>历史数据里出现一个坏日期，不该让整个接种表 500——那会让用户以为所有记录都坏了。
     * 单行退化成"未安排"是更小的代价。
     */
    private static LocalDate parseDateOrNull(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(text.trim());
        } catch (DateTimeParseException ex) {
            log.warn("日期格式异常，按未安排处理 value={}", text);
            return null;
        }
    }

    private static String trimToNull(String text) {
        if (text == null) {
            return null;
        }
        String trimmed = text.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private LocalDate today() {
        return LocalDate.now(clock.withZone(ZONE));
    }

    // ------------------------------------------------------------------ 异常

    private static BizException itemMissing() {
        return BizException.notFound(4011, "接种计划项不存在或已被移除");
    }

    private static BizException vaccineGone() {
        return BizException.notFound(4011, "该疫苗已下架");
    }

    private static BizException diseaseGone() {
        return BizException.notFound(4012, "疾病介绍不存在或已下架");
    }

    /**
     * CAS 影响 0 行。
     *
     * <p>最常见的原因是另一台设备刚改过这一剂（把状态改成了 {@code done}）。
     * 报 5022 让前端刷新，而不是 200 假装成功——后者会让界面停留在已经不成立的状态上。
     */
    private static BizException statusChanged() {
        return BizException.conflict(5022, "这一剂的状态刚被改过，请刷新后重试");
    }

    // ------------------------------------------------------------------ 入参

    /**
     * 添加目录疫苗的入参。
     *
     * <p>{@code schemeId} 可空（取默认方案）；{@code startDoseNo} / {@code doseCount} 可空
     * （从第 1 剂起、加到方案末尾）。<b>没有任何品种专属的默认值</b>——
     * "流感首次 2 剂"这类规则本版不进代码（设计稿 D8）。
     */
    public record AddVaccineCommand(Long vaccineId, Long schemeId, Integer startDoseNo,
                                    Integer doseCount, String plannedOn, boolean confirm) {
    }

    /**
     * 添加自定义疫苗的入参。
     *
     * <p>新式：{@code doses} 给出这一组的全部剂次（第 1 剂起连续），每剂的 {@code plannedOn}
     * 可空表示"还没定日子"。旧式：{@code doseNo/doseTotal/plannedOn} 只加一剂、自成一组。
     * 两种同时传时以 {@code doses} 为准。
     */
    public record AddCustomCommand(String name, List<CustomDose> doses,
                                   Integer doseNo, Integer doseTotal, String plannedOn, boolean confirm) {
    }

    /** 自定义疫苗计划里的一剂：{@code plannedOn} 可空。 */
    public record CustomDose(Integer doseNo, String plannedOn) {
    }

    /**
     * 状态机入参。
     *
     * <p>{@code status} 必填三态；{@code plannedOn} 只在 {@code pending → pending} 时读；
     * {@code shiftFollowing} 缺省 {@code true}（"同时顺延后续 N 剂"默认勾选，用户可关）。
     */
    public record UpdateCommand(String status, String plannedOn, Boolean shiftFollowing,
                                String vaccinatedOn, String place, String note, String skipReason) {
    }

    /** 清空未使用的导入告警用。 */
}
