package io.github.lemnum.growth.application.growth;

import io.github.lemnum.growth.application.error.BizException;
import io.github.lemnum.growth.application.family.FamilyService;
import io.github.lemnum.growth.application.model.Views.ChildView;
import io.github.lemnum.growth.application.model.Views.GrowthItem;
import io.github.lemnum.growth.application.model.Views.GrowthPage;
import io.github.lemnum.growth.application.model.Views.GrowthPoint;
import io.github.lemnum.growth.application.model.Views.GrowthReferenceView;
import io.github.lemnum.growth.application.model.Views.GrowthRow;
import io.github.lemnum.growth.application.model.Views.GrowthSeries;
import io.github.lemnum.growth.application.model.Views.MemberView;
import io.github.lemnum.growth.application.port.FamilyStore;
import io.github.lemnum.growth.application.port.GrowthStore;
import io.github.lemnum.growth.common.business.growth.GrowthAgeRules;
import io.github.lemnum.growth.common.domain.growth.GrowthRecord;
import io.github.lemnum.growth.common.domain.growth.GrowthRecordRepository;
import io.github.lemnum.growth.common.domain.growth.GrowthReference;
import io.github.lemnum.growth.common.domain.growth.GrowthRules;
import io.github.lemnum.growth.common.domain.shared.CivilDay;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * 生长记录：身高 / 体重 / 头围，一个宝宝一天一条，外加百分位参考曲线。
 *
 * <p>六条定得比较硬的规则：
 * <ol>
 *   <li><b>三项全空直接拒</b>（400/1045）。一条什么都没量的记录在列表里是一行三个"—"，
 *       除了占位没有别的用途，而它会占掉那一天的唯一位置（一天一条），
 *       让用户当天真正想记的那次量不进来。</li>
 *   <li><b>同日重复返回 409/5017 而不是覆盖</b>。静默覆盖会让"手滑把日期填成上周三"
 *       把上周三的数据擦掉，而用户看不到任何提示。前端拿到 5017 应转去编辑那一天。</li>
 *   <li><b>月龄由服务端算，不落库</b>。它等于 {@code measuredOn − birthday}，
 *       档案支持改生日，一旦落库就会在改生日后集体错位。</li>
 *   <li><b>没量的一项写 {@code NULL} 而不是 0</b>。0 厘米会在曲线上画出一个贴地点，
 *       看起来像"这个月一点没长"——那是完全不同的结论。</li>
 *   <li><b>三项范围校验在用例层做一遍，只做一遍</b>（400/1046）。前端再抄一份就是养两套
 *       会漂移的判断，而漂移之后"填了 300 cm 没报错"会被当成服务端放行。</li>
 *   <li><b>写操作要 {@code growth.edit}</b>，读操作任何成员都行，冷静期也读得到——
 *       "这阵子不让写"和"连看都不让看"是两件事（07 §2.2）。</li>
 * </ol>
 *
 * <p>没有 {@code @Transactional}：这里的每个用例都是"一条 INSERT / 一条 UPDATE 加几次读"，
 * 开事务只是把单写者的 SQLite 锁多持有几毫秒。唯一需要原子性的那条规则（一天一条）
 * 由唯一索引保证，本来就绕不开事务边界。
 */
@Service
public class GrowthService {

    private static final Logger log = LoggerFactory.getLogger(GrowthService.class);

    /** 与家庭改名、审核配额同一条日界线：东八区固定 +480 分钟（无夏令时）。 */
    private static final int TZ_OFFSET_MINUTES = 480;

    private static final int DEFAULT_PAGE_SIZE = 20;
    /**
     * 上限 100：曲线要一次拿全量，列表却在翻页。允许 {@code pageSize=10000} 等于给了一个
     * "一次拉全部"的后门，而那条路径将来一定会被前端拿来省事，然后在大孩子的家庭里变慢。
     */
    private static final int MAX_PAGE_SIZE = 100;

    private final GrowthStore growths;
    private final GrowthRecordRepository growthRecords;
    private final FamilyStore families;
    private final FamilyService familyService;
    private final Clock clock;

    public GrowthService(GrowthStore growths, GrowthRecordRepository growthRecords,
                         FamilyStore families, FamilyService familyService, Clock clock) {
        this.growths = growths;
        this.growthRecords = growthRecords;
        this.families = families;
        this.familyService = familyService;
        this.clock = clock;
    }

    // ------------------------------------------------------------------ 读

    /**
     * 列表：按测量日倒序（最近一次在最前），分页形状与回收站/管理端一致。
     *
     * <p>读路径不要求家庭 {@code writable}：冷静期与宝宝删除倒计时里，记录仍然要看得见——
     * 否则家人会以为"数据被删了"，而实际上只是不能写。
     */
    public GrowthPage list(long userId, long familyId, long childId, Integer page, Integer pageSize) {
        familyService.requireMember(familyId, userId, false);
        ChildView child = familyService.requireChild(familyId, childId);

        int size = normalizePageSize(pageSize);
        int current = page == null || page < 1 ? 1 : page;
        long total = growths.count(childId);
        List<GrowthItem> items = growths.page(childId, (current - 1) * size, size).stream()
                .map(row -> toItem(row, child.birthday()))
                .toList();
        return new GrowthPage(total, current, size, items);
    }

    /**
     * 曲线数据：自家点 + 百分位参考线。
     *
     * <p>{@code reference} 为 {@code null} 的两种情况：性别未知，或指标是头围。
     * 前端据此只画自家点并给一句说明，<b>不要</b>拿身高体重的表硬套——
     * 两条来源不同的曲线画在一起，家长一眼就能看出来。
     */
    public GrowthSeries series(long userId, long familyId, long childId, String metric) {
        familyService.requireMember(familyId, userId, false);
        ChildView child = familyService.requireChild(familyId, childId);
        metric = GrowthRules.requireMetric(metric);

        List<GrowthPoint> points = new ArrayList<>();
        for (GrowthRow row : growths.listAsc(childId)) {
            Double value = valueOf(row, metric);
            if (value == null) {
                // 这一条没量这个指标：不进曲线。塞一个 null 进去只会让折线在该处断开，
                // 而断开的位置说明不了任何事
                continue;
            }
            points.add(new GrowthPoint(row.id(), row.measuredOn(),
                    ageMonths(child.birthday(), row.measuredOn()), value));
        }

        String gender = families.findChildBrief(childId)
                .map(brief -> brief.gender())
                .orElse("unknown");
        return new GrowthSeries(metric, GrowthRules.unitOf(metric), referenceOf(metric, gender), points);
    }

    // ------------------------------------------------------------------ 写

    /** 新增一条。同一天已有记录 → 409/5017（让前端转去编辑，而不是再插一条）。 */
    public GrowthItem create(long userId, long familyId, long childId, String measuredOn,
                             Double heightCm, Double weightKg, Double headCm) {
        ChildView child = requireEditor(familyId, userId, childId);
        GrowthRecord record = GrowthRecord.measure(measuredOn, birthdayOrNull(child.birthday()),
                todayDay(), heightCm, weightKg, headCm);
        long recordId = growthRecords.create(familyId, childId, record, userId, clock.millis());
        log.info("生长记录新增 familyId={} childId={} recordId={} day={} by={}",
                familyId, childId, recordId, record.getMeasuredOn().iso(), userId);
        return reload(familyId, childId, recordId, child.birthday());
    }

    /**
     * 整包替换某一条：漏传的字段等于清空（与编辑日记同一套语义，不做 PATCH）。
     *
     * <p>改日期撞上已有记录同样是 409/5017——两个日期合并成一条是"丢数据"的另一种写法，
     * 而用户本来只是想改个日期。
     */
    public GrowthItem update(long userId, long familyId, long childId, long recordId,
                             String measuredOn, Double heightCm, Double weightKg, Double headCm) {
        ChildView child = requireEditor(familyId, userId, childId);
        GrowthRecord record = GrowthRecord.measure(measuredOn, birthdayOrNull(child.birthday()),
                todayDay(), heightCm, weightKg, headCm);
        requireRecord(familyId, childId, recordId);
        growthRecords.update(familyId, childId, recordId, record, clock.millis());
        log.info("生长记录更新 familyId={} childId={} recordId={} day={} by={}",
                familyId, childId, recordId, record.getMeasuredOn().iso(), userId);
        return reload(familyId, childId, recordId, child.birthday());
    }

    /**
     * 软删。<b>不提供用户侧恢复</b>：日记进回收站是因为它是一段内容，删错了损失不可重来；
     * 而生长记录就是一个数，删错了照着量一次重填即可，给它一个回收站只会让列表多一层。
     */
    public void delete(long userId, long familyId, long childId, long recordId) {
        requireEditor(familyId, userId, childId);
        growthRecords.softDelete(familyId, childId, recordId, userId, clock.millis());
        log.info("生长记录删除 familyId={} childId={} recordId={} by={}",
                familyId, childId, recordId, userId);
    }

    // ------------------------------------------------------------------ 内部

    /**
     * 写路径的统一鉴权：家庭可写 → 宝宝不在删除倒计时 → {@code growth.edit}。
     *
     * <p>顺序照抄发日记那条链，<b>不调换</b>：两处顺序不同，同一个人在同一状态下
     * 发日记报 3007、记生长报 3012，用户会以为是不同的两个问题。
     *
     * <p>返回宝宝档案：调用方都要用它算月龄（{@code measuredOn − birthday}），
     * 顺手复用 {@code requireChildWritable} 已经取回的那一行，不再查一次。
     */
    private ChildView requireEditor(long familyId, long userId, long childId) {
        MemberView member = familyService.requireMember(familyId, userId, true);
        ChildView child = familyService.requireChildWritable(familyId, childId);
        if (!familyService.switchAllows(familyId, member, "growth.edit")) {
            throw BizException.forbidden(3007, "创建者已关闭编辑生长记录的权限");
        }
        return child;
    }

    private void requireRecord(long familyId, long childId, long recordId) {
        growths.find(familyId, childId, recordId).orElseThrow(GrowthService::recordMissing);
    }

    private GrowthItem reload(long familyId, long childId, long recordId, String birthday) {
        GrowthRow row = growths.find(familyId, childId, recordId)
                .orElseThrow(GrowthService::recordMissing);
        return toItem(row, birthday);
    }

    private GrowthItem toItem(GrowthRow row, String birthday) {
        return new GrowthItem(row.id(), row.measuredOn(), ageMonths(birthday, row.measuredOn()),
                GrowthRules.cmFromMm(row.heightMm()), GrowthRules.kgFromG(row.weightG()),
                GrowthRules.cmFromMm(row.headMm()),
                row.recordedByName(), row.recordedByRelation(), row.createdAt());
    }

    private GrowthReferenceView referenceOf(String metric, String gender) {
        GrowthReference.Table table = GrowthReference.of(metric, gender);
        if (table == null) {
            return null;
        }
        List<Integer> ages = new ArrayList<>(table.ageMonths().length);
        List<Double> p3 = new ArrayList<>(table.p3().length);
        List<Double> p50 = new ArrayList<>(table.p50().length);
        List<Double> p97 = new ArrayList<>(table.p97().length);
        for (int i = 0; i < table.ageMonths().length; i++) {
            ages.add(table.ageMonths()[i]);
            p3.add(table.p3()[i]);
            p50.add(table.p50()[i]);
            p97.add(table.p97()[i]);
        }
        return new GrowthReferenceView(GrowthReference.SOURCE, ages, p3, p50, p97);
    }

    private static Double valueOf(GrowthRow row, String metric) {
        return GrowthRules.valueOf(metric, row.heightMm(), row.weightG(), row.headMm());
    }

    /**
     * 月龄 = (测量日 − 生日) / 30.4375，保留一位小数。
     *
     * <p>保留一位是给"列表写 6 个月、图上落在 5.6 个月"这种差别一个共同来源：
     * 两处都用这个数，前端只负责四舍五入显示。
     *
     * <p>生日格式异常（历史数据）时返回 0 而不是抛异常：一条记录算不出月龄，
     * 不该让整个列表 500——那会让用户以为所有数据都坏了。
     */
    private static double ageMonths(String birthday, String measuredOn) {
        Double age = GrowthAgeRules.ageMonths(birthday, measuredOn);
        if (age == null) {
            log.warn("生日或测量日格式异常，月龄按 0 处理 birthday={} measuredOn={}", birthday, measuredOn);
            return 0;
        }
        return age;
    }

    /** 宝宝生日：格式异常（历史数据）返回 null 并告警，由聚合跳过"不早于生日"这一条。 */
    private static CivilDay birthdayOrNull(String birthday) {
        CivilDay day = CivilDay.parse(birthday);
        if (day == null) {
            log.warn("宝宝生日格式异常，跳过日期下限校验 birthday={}", birthday);
        }
        return day;
    }

    private CivilDay todayDay() {
        return CivilDay.ofLocalMillis(clock.millis(), TZ_OFFSET_MINUTES);
    }

    private static BizException recordMissing() {
        return BizException.notFound(4006, "这条生长记录不存在或已被删除");
    }

    private static int normalizePageSize(Integer pageSize) {
        if (pageSize == null || pageSize < 1) {
            return DEFAULT_PAGE_SIZE;
        }
        return Math.min(pageSize, MAX_PAGE_SIZE);
    }
}
