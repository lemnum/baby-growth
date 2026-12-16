package io.github.lemnum.growth.application.admin;

import io.github.lemnum.growth.application.auth.AccessPolicy;
import io.github.lemnum.growth.application.error.BizException;
import io.github.lemnum.growth.application.model.Views.AdminConfigItem;
import io.github.lemnum.growth.application.model.Views.ConfigOption;
import io.github.lemnum.growth.application.port.AdminConfigStore;
import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 系统配置的在线读写。
 *
 * <p><b>白名单，不是"随便改"</b>。{@code system_config} 里有些键改错会让系统起不来或悄悄跑偏，
 * 例如 {@code registration_invite_channels} 写成未知载体、{@code file_retention_days} 改成 0
 * （清理任务会把刚传的图删掉）。所以这里只放开"运营真的会调"的那些，
 * 每个键带类型与值域，越界的请求在写库之前就被拒掉。
 *
 * <p>不在白名单里的键返回 {@code 400/1039} 而不是 404：配置接口是存在的，
 * 只是这个键不允许在线改——运维该改代码或走迁移，不是去翻接口。
 */
@Service
public class AdminConfigService {

    private static final Logger log = LoggerFactory.getLogger(AdminConfigService.class);

    private static final String TYPE_BOOL = "bool";
    private static final String TYPE_INT = "int";
    private static final String TYPE_LIST = "list";
    private static final String TYPE_ENUM = "enum";

    /**
     * 一条配置的规格。{@code min}/{@code max} 只对 int 有意义；{@code defaultValue} 用于
     * "库里还没有这一行"时给前端一个能显示的值（V3 种子里大多数键都有，但 V9 之后可能会有新增）。
     */
    private record Spec(String key, String label, String type, String hint,
                        int min, int max, String defaultValue) {
    }

    private static final List<Spec> SPEC_LIST = List.of(
            new Spec("registration_open", "微信直接进入时自动建号", TYPE_BOOL,
                    "打开后任何微信点开小程序都会立刻拥有账号，两种邀请都不再需要。只在应急时开",
                    0, 0, "false"),
            new Spec("demo_mode_enabled", "示例模式（免登录浏览 demo）", TYPE_BOOL,
                    "打开后没有账号的微信打开小程序直接看示例内容（虚构数据、只读），"
                            + "登录页也提供「先看示例」；关掉后回到原来的登录页。默认关",
                    0, 0, "false"),
            new Spec("registration_invite_channels", "邀请方式", TYPE_LIST,
                    "可选邀请码或手机号，逗号分隔。邀请码是 8 位，手机号按号码邀请",
                    0, 0, "code,phone"),
            new Spec("registration_invite_ttl_hours", "邀请默认有效期（小时）", TYPE_INT,
                    "新建邀请时的默认时长，1–720", 1, 720, "24"),
            new Spec("registration_invite_max_uses", "邀请默认可用次数", TYPE_INT,
                    "新建邀请时的默认次数，1–50", 1, 50, "1"),
            new Spec("default_family_limit_normal", "普通用户家庭配额", TYPE_INT,
                    "0 表示不允许创建家庭（只能被邀请加入），否则是可建家庭数，0–50", 0, 50, "1"),
            new Spec("default_family_limit_member", "会员可建家庭数", TYPE_INT,
                    "会员账号默认可建的家庭数，1–50", 1, 50, "3"),
            new Spec("max_family_members", "家庭人数上限", TYPE_INT,
                    "一个家庭最多几位家人，2–50", 2, 50, "20"),
            new Spec("file_retention_days", "回收站保留天数", TYPE_INT,
                    "只影响此后新进回收站的文件，已经进了的按进站时的天数走。下限 7", 7, 365, "30"),
            new Spec("family_purge_delay_days", "家庭删除冷静期（天）", TYPE_INT,
                    "创建者二次确认后还要等几天才真正清理，7–30", 7, 30, "7"),
            new Spec("sms_interval_seconds", "同号发送间隔（秒）", TYPE_INT,
                    "同一手机号两次发码的最短间隔，30–600", 30, 600, "60"),
            new Spec("sms_daily_per_phone", "同号每日上限", TYPE_INT,
                    "同一手机号 24 小时内最多发几条，1–50", 1, 50, "5"),
            new Spec("sms_hourly_per_ip", "同 IP 每小时上限", TYPE_INT,
                    "同一 IP 一小时内的发送条数上限，1–200", 1, 200, "10"),
            new Spec("sms_daily_total_alert", "全站日发送告警线", TYPE_INT,
                    "当日发送量超过这个数会记告警日志，10–100000", 10, 100000, "500"),
            new Spec("audit_text_mode", "文本审核策略", TYPE_ENUM,
                    "enforce=送审 / off=直接通过。关掉后日记标题正文不再送审，改完立即生效", 0, 0, "enforce"),
            new Spec("audit_image_mode", "图片审核策略", TYPE_ENUM,
                    "enforce=送审 / off=直接通过。关掉后日记配图与档案图都不再送审，改完立即生效",
                    0, 0, "enforce"));

    /**
     * enum 的可选项：顺序即前端展示与错误提示的顺序，{@code label} 一并下发。
     *
     * <p>放独立 map 而不是塞进 {@link Spec}：只有两项枚举，不值得让其余十几个构造都多传一个参数。
     * 配错值在 {@code normalize} 就被拒，不会写进库。
     */
    private static final Map<String, List<ConfigOption>> ENUM_OPTIONS = Map.of(
            "audit_text_mode", List.of(new ConfigOption("enforce", "送审"),
                    new ConfigOption("off", "直接通过")),
            "audit_image_mode", List.of(new ConfigOption("enforce", "送审"),
                    new ConfigOption("off", "直接通过")));

    private static final Map<String, Spec> SPECS;

    static {
        Map<String, Spec> map = new LinkedHashMap<>();
        for (Spec spec : SPEC_LIST) {
            map.put(spec.key(), spec);
        }
        SPECS = Map.copyOf(map);
    }

    private final AdminConfigStore store;
    private final AccessPolicy access;
    private final AdminAuditService audit;
    private final Clock clock;

    public AdminConfigService(AdminConfigStore store, AccessPolicy access,
                              AdminAuditService audit, Clock clock) {
        this.store = store;
        this.access = access;
        this.audit = audit;
        this.clock = clock;
    }

    /**
     * 白名单里的全部项，按固定顺序给。
     *
     * <p>库里没有的行用默认值补上：前端不该出现"这一项突然不显示"——
     * 那看起来像功能坏了，而实际只是这一行还没被写过。
     */
    public List<AdminConfigItem> list(long operatorId) {
        access.require(operatorId, "config.read");
        Map<String, AdminConfigItem> stored = new LinkedHashMap<>();
        for (AdminConfigItem item : store.list()) {
            stored.put(item.key(), item);
        }
        List<AdminConfigItem> out = new ArrayList<>(SPEC_LIST.size());
        for (Spec spec : SPEC_LIST) {
            AdminConfigItem storedItem = stored.get(spec.key());
            if (storedItem == null) {
                out.add(view(spec, spec.defaultValue(), null, 0));
            } else {
                out.add(view(spec, storedItem.value(), storedItem.updatedBy(), storedItem.updatedAt()));
            }
        }
        return out;
    }

    /**
     * 拼一行对外视图：label / hint / options 一律从白名单取，存储层只提供值与时间。
     */
    private AdminConfigItem view(Spec spec, String value, Long updatedBy, long updatedAt) {
        return new AdminConfigItem(spec.key(), value, spec.type(), spec.label(), spec.hint(),
                ENUM_OPTIONS.get(spec.key()), updatedBy, updatedAt);
    }

    /**
     * 改一项。值在写库前校验并归一化（{@code TRUE} → {@code true}，带空格 → 去掉）。
     *
     * <p>幂等：值没变就直接返回，不写审计——重复保存不该在审计里留下两条一样的记录。
     */
    @Transactional
    public AdminConfigItem write(long operatorId, String key, String value) {
        Spec spec = SPECS.get(key);
        if (spec == null) {
            // 未知键：先按"能读配置"判一次再报 1039。否则无权限的人可以靠"400 还是 403"
            // 的差异把白名单探出来
            access.require(operatorId, "config.read");
            throw BizException.badRequest(1039, "这个配置不支持在线修改：" + key);
        }
        access.require(operatorId, writeCode(spec.key()));

        String normalized = normalize(spec, value);
        Optional<AdminConfigItem> current = store.find(key);
        String before = current.map(AdminConfigItem::value).orElse(null);
        if (normalized.equals(before)) {
            return current
                    .map(c -> view(spec, c.value(), c.updatedBy(), c.updatedAt()))
                    .orElseGet(() -> view(spec, normalized, operatorId, clock.millis()));
        }

        long now = clock.millis();
        store.upsert(key, normalized, spec.type(), spec.hint(), operatorId, now);

        audit.record(operatorId, AdminAuditService.TARGET_CONFIG, null, "config.write",
                "{\"key\":\"" + key + "\",\"value\":" + quote(before) + "}",
                "{\"key\":\"" + key + "\",\"value\":\"" + normalized + "\"}");
        log.info("管理员改配置 operator={} key={} {} -> {}", operatorId, key, before, normalized);

        return store.find(key)
                .map(c -> view(spec, c.value(), c.updatedBy(), c.updatedAt()))
                .orElseThrow(() -> new IllegalStateException("刚写入的配置读不到：" + key));
    }

    // ------------------------------------------------------------------ 内部

    /**
     * 配置键 → 写权限码。
     *
     * <p>按前缀分组而不是逐键映射：V2 里这四个 permission 就是按"注册 / 短信 / 保留 / 家庭"
     * 分的组，逐键写死会在下次加一个 {@code sms_*} 键时漏掉，而漏掉的表现是
     * "管理员改不动一个配置，但不知道是被哪个权限拦的"。
     */
    private static String writeCode(String key) {
        if (key.startsWith("registration_") || key.startsWith("demo_")) {
            // 示例模式属于"入口 / 准入"配置：能改谁能进的人，才该能决定"未登录能看什么"
            return "config.registration.write";
        }
        if (key.startsWith("sms_")) {
            return "config.sms.write";
        }
        // 关审核是安全相关动作，单独一个权限码，不并进其它配置项
        if (key.startsWith("audit_")) {
            return "config.audit.write";
        }
        if (key.startsWith("file_retention")) {
            return "config.retention.write";
        }
        // 剩下的都是家庭配额与上限：default_family_limit_* / max_family_members / family_purge_delay_days
        return "config.family.write";
    }

    private String normalize(Spec spec, String value) {
        String raw = value == null ? "" : value.trim();
        if (raw.isEmpty()) {
            throw BizException.badRequest(1039, spec.label() + "不能为空");
        }
        switch (spec.type()) {
            case TYPE_BOOL -> {
                String lower = raw.toLowerCase();
                if (!lower.equals("true") && !lower.equals("false")) {
                    throw BizException.badRequest(1039, spec.label() + "只能是 true 或 false");
                }
                return lower;
            }
            case TYPE_INT -> {
                int parsed;
                try {
                    parsed = Integer.parseInt(raw);
                } catch (NumberFormatException ex) {
                    throw BizException.badRequest(1039, spec.label() + "必须是整数");
                }
                if (parsed < spec.min() || parsed > spec.max()) {
                    throw BizException.badRequest(1039,
                            spec.label() + "必须在 " + spec.min() + "–" + spec.max() + " 之间");
                }
                return Integer.toString(parsed);
            }
            case TYPE_LIST -> {
                Set<String> items = new LinkedHashSet<>();
                for (String part : raw.split(",")) {
                    String item = part.trim().toLowerCase();
                    if (item.isEmpty()) {
                        continue;
                    }
                    if (!List.of("code", "phone", "email").contains(item)) {
                        throw BizException.badRequest(1039, "未知的邀请载体：" + item);
                    }
                    items.add(item);
                }
                if (items.isEmpty()) {
                    throw BizException.badRequest(1039, spec.label() + "至少要有一个值");
                }
                return String.join(",", items);
            }
            case TYPE_ENUM -> {
                String lower = raw.toLowerCase();
                List<ConfigOption> options = ENUM_OPTIONS.getOrDefault(spec.key(), List.of());
                if (options.stream().noneMatch(option -> option.value().equals(lower))) {
                    throw BizException.badRequest(1039, spec.label() + "只能是 "
                            + String.join(" / ", options.stream().map(ConfigOption::label).toList()));
                }
                return lower;
            }
            default -> throw new IllegalStateException("未知配置类型：" + spec.type());
        }
    }

    /** 审计里的 before 可能为空（这一行以前不存在），用 JSON 的 null 表达，别写成空字符串。 */
    private String quote(String value) {
        return value == null ? "null" : "\"" + value + "\"";
    }
}
