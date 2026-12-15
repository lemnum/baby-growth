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
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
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

    /** 与家庭改名、审核配额同一条日界线：容器里通常是 UTC，而"今天"是东八区的今天。 */
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    /** 月龄换算分母：365.25 / 12。用整月 30 天会让 12 个月的孩子算成 12.2 个月。 */
    private static final double DAYS_PER_MONTH = 30.4375;

    private static final double HEIGHT_MIN_CM = 30;
    private static final double HEIGHT_MAX_CM = 250;
    private static final double WEIGHT_MIN_KG = 0.5;
    private static final double WEIGHT_MAX_KG = 150;
    private static final double HEAD_MIN_CM = 20;
    private static final double HEAD_MAX_CM = 70;

    private static final int DEFAULT_PAGE_SIZE = 20;
    /**
     * 上限 100：曲线要一次拿全量，列表却在翻页。允许 {@code pageSize=10000} 等于给了一个
     * "一次拉全部"的后门，而那条路径将来一定会被前端拿来省事，然后在大孩子的家庭里变慢。
     */
    private static final int MAX_PAGE_SIZE = 100;

    private static final Set<String> METRICS = Set.of("height", "weight", "head");

    private final GrowthStore growths;
    private final FamilyStore families;
    private final FamilyService familyService;
    private final Clock clock;

    public GrowthService(GrowthStore growths, FamilyStore families, FamilyService familyService,
                         Clock clock) {
        this.growths = growths;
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
        if (metric == null || !METRICS.contains(metric)) {
            throw BizException.badRequest(1045, "metric 只能是 height、weight 或 head");
        }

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
        return new GrowthSeries(metric, unitOf(metric), referenceOf(metric, gender), points);
    }

    // ------------------------------------------------------------------ 写

    /** 新增一条。同一天已有记录 → 409/5017（让前端转去编辑，而不是再插一条）。 */
    public GrowthItem create(long userId, long familyId, long childId, String measuredOn,
                             Double heightCm, Double weightKg, Double headCm) {
        ChildView child = requireEditor(familyId, userId, childId);

        requireAnyInput(heightCm, weightKg, headCm);
        String day = normalizeMeasuredOn(measuredOn, child.birthday());
        Integer heightMm = toMm("身高", heightCm, HEIGHT_MIN_CM, HEIGHT_MAX_CM);
        Integer weightG = toG("体重", weightKg, WEIGHT_MIN_KG, WEIGHT_MAX_KG);
        Integer headMm = toMm("头围", headCm, HEAD_MIN_CM, HEAD_MAX_CM);

        // 先查一次只为报错更快、更清楚；真正的保证是唯一索引（两个人同时提交时，
        // 两边都会查到"没有"）。所以下面还要接住 DuplicateKeyException
        if (growths.existsOnDate(childId, day, null)) {
            throw dayTaken();
        }
        long recordId;
        try {
            recordId = growths.create(familyId, childId, day, heightMm, weightG, headMm,
                    userId, clock.millis());
        } catch (DuplicateKeyException ex) {
            throw dayTaken();
        }
        log.info("生长记录新增 familyId={} childId={} recordId={} day={} by={}",
                familyId, childId, recordId, day, userId);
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

        requireAnyInput(heightCm, weightKg, headCm);
        String day = normalizeMeasuredOn(measuredOn, child.birthday());
        Integer heightMm = toMm("身高", heightCm, HEIGHT_MIN_CM, HEIGHT_MAX_CM);
        Integer weightG = toG("体重", weightKg, WEIGHT_MIN_KG, WEIGHT_MAX_KG);
        Integer headMm = toMm("头围", headCm, HEAD_MIN_CM, HEAD_MAX_CM);

        requireRecord(familyId, childId, recordId);
        // 排除自己：只改身高不改日期时，不能被他自己的那一行挡住
        if (growths.existsOnDate(childId, day, recordId)) {
            throw dayTaken();
        }
        boolean updated;
        try {
            updated = growths.update(familyId, childId, recordId, day,
                    heightMm, weightG, headMm, clock.millis());
        } catch (DuplicateKeyException ex) {
            throw dayTaken();
        }
        if (!updated) {
            // 读详情到写下去之间，别人把它删了。404 而不是"改成功了"：
            // 后者会让前端继续显示一条已经不在库里的记录
            throw recordMissing();
        }
        log.info("生长记录更新 familyId={} childId={} recordId={} day={} by={}",
                familyId, childId, recordId, day, userId);
        return reload(familyId, childId, recordId, child.birthday());
    }

    /**
     * 软删。<b>不提供用户侧恢复</b>：日记进回收站是因为它是一段内容，删错了损失不可重来；
     * 而生长记录就是一个数，删错了照着量一次重填即可，给它一个回收站只会让列表多一层。
     */
    public void delete(long userId, long familyId, long childId, long recordId) {
        requireEditor(familyId, userId, childId);
        if (!growths.softDelete(familyId, childId, recordId, userId, clock.millis())) {
            throw recordMissing();
        }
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
                cm(row.heightMm()), kg(row.weightG()), cm(row.headMm()),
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

    private static String unitOf(String metric) {
        return "weight".equals(metric) ? "kg" : "cm";
    }

    private static Double valueOf(GrowthRow row, String metric) {
        return switch (metric) {
            case "height" -> cm(row.heightMm());
            case "weight" -> kg(row.weightG());
            case "head" -> cm(row.headMm());
            default -> null;
        };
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
        try {
            long days = ChronoUnit.DAYS.between(LocalDate.parse(birthday), LocalDate.parse(measuredOn));
            return Math.round(days / DAYS_PER_MONTH * 10) / 10.0;
        } catch (DateTimeParseException ex) {
            log.warn("生日或测量日格式异常，月龄按 0 处理 birthday={} measuredOn={}", birthday, measuredOn);
            return 0;
        }
    }

    /**
     * 日期归一化：格式、不晚于今天、不早于生日。三种违反共用一个码（400/1047），
     * 文案分开——前端只需要知道"日期这块不对"，用户需要知道具体哪里不对。
     */
    private String normalizeMeasuredOn(String measuredOn, String birthday) {
        String text = measuredOn == null ? "" : measuredOn.trim();
        LocalDate day;
        try {
            day = LocalDate.parse(text);
        } catch (DateTimeParseException ex) {
            throw BizException.badRequest(1047, "日期格式不对，应写成 2026-11-20 这样");
        }
        LocalDate today = LocalDate.now(clock.withZone(ZONE));
        if (day.isAfter(today)) {
            throw BizException.badRequest(1047, "测量日期不能晚于今天");
        }
        try {
            LocalDate born = LocalDate.parse(birthday);
            if (day.isBefore(born)) {
                throw BizException.badRequest(1047, "测量日期不能早于宝宝的生日");
            }
        } catch (DateTimeParseException ex) {
            // 生日本身不规范：不因此拒绝这次写入（历史数据的问题不该由家长来承担），
            // 只跳过"不早于生日"这一条，格式与"不晚于今天"仍然生效
            log.warn("宝宝生日格式异常，跳过日期下限校验 birthday={}", birthday);
        }
        return day.toString();
    }

    private static Integer toMm(String label, Double cm, double min, double max) {
        if (cm == null) {
            return null;
        }
        requireRange(label, cm, min, max, "cm");
        return (int) Math.round(cm * 10);
    }

    private static Integer toG(String label, Double kg, double min, double max) {
        if (kg == null) {
            return null;
        }
        requireRange(label, kg, min, max, "kg");
        return (int) Math.round(kg * 1000);
    }

    /**
     * 范围校验只看输入值，不看放大后的整数：{@code 249.99} 该放过，放大成 2500 也仍然是
     * 249.99 cm；反过来拿整数去比，边界会跟着单位一起漂。
     */
    private static void requireRange(String label, double value, double min, double max, String unit) {
        if (!Double.isFinite(value) || value < min || value > max) {
            throw BizException.badRequest(1046,
                    label + "应在 " + trimNumber(min) + "–" + trimNumber(max) + " " + unit + " 之间");
        }
    }

    private static void requireAnyInput(Double heightCm, Double weightKg, Double headCm) {
        if (heightCm == null && weightKg == null && headCm == null) {
            throw BizException.badRequest(1045, "身高、体重、头围至少填一项");
        }
    }

    /** 30.0 打印成 "30"，0.5 打印成 "0.5"：错误文案里出现 "30.0–250.0" 很像程序在说话。 */
    private static String trimNumber(double value) {
        return value == Math.rint(value) ? String.valueOf((long) value) : String.valueOf(value);
    }

    private static Double cm(Integer mm) {
        return mm == null ? null : mm / 10.0;
    }

    private static Double kg(Integer g) {
        return g == null ? null : g / 1000.0;
    }

    private static int normalizePageSize(Integer pageSize) {
        if (pageSize == null || pageSize < 1) {
            return DEFAULT_PAGE_SIZE;
        }
        return Math.min(pageSize, MAX_PAGE_SIZE);
    }

    private static BizException dayTaken() {
        return BizException.conflict(5017, "这一天已经有记录了，直接改那一条就好");
    }

    private static BizException recordMissing() {
        return BizException.notFound(4006, "这条生长记录不存在或已被删除");
    }
}
