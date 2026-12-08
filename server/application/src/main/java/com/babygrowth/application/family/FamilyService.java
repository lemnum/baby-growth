package com.babygrowth.application.family;

import com.babygrowth.application.error.BizException;
import com.babygrowth.application.model.Views.ChildBrief;
import com.babygrowth.application.model.Views.ChildView;
import com.babygrowth.application.model.Views.FamilyProfile;
import com.babygrowth.application.model.Views.FamilySummary;
import com.babygrowth.application.model.Views.MemberView;
import com.babygrowth.application.model.Views.MyFamiliesView;
import com.babygrowth.application.model.Views.MyFamilyView;
import com.babygrowth.application.model.Views.SwitchView;
import com.babygrowth.application.port.AuthStore;
import com.babygrowth.application.port.FamilyStore;
import com.babygrowth.application.port.SystemConfigPort;
import com.babygrowth.application.config.SensitiveWordGuard;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 家庭与宝宝档案用例。
 *
 * <p>家庭级鉴权全部走 {@link #requireMember}：它一次取回"成员 + 家庭状态"，
 * 查不到返回 <b>404 而不是 403</b>——403 等于告诉攻击者这个家庭存在，配合 ID 遍历就能枚举全站。
 */
@Service
public class FamilyService {

    private static final Logger log = LoggerFactory.getLogger(FamilyService.class);

    /**
     * 可开关的 5 项。
     *
     * <p>写死在代码里、不放进 {@code sys_permission} 的列：加列等于允许运行时改开关机制本身，
     * 而这 5 项是机制的一部分，改它应当改代码（08 §8.2）。
     */
    public static final List<String> SWITCHABLE_PERMS = List.of(
            "child.edit", "diary.post", "diary.comment", "diary.delete.own", "comment.delete.own");

    /** 改名频率按东八区自然日算，和审核配额同一条日界线（容器里通常是 UTC）。 */
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    private final FamilyStore families;
    private final AuthStore auth;
    private final SystemConfigPort config;
    private final SensitiveWordGuard sensitiveWords;
    private final Clock clock;

    public FamilyService(FamilyStore families, AuthStore auth, SystemConfigPort config,
                         SensitiveWordGuard sensitiveWords, Clock clock) {
        this.families = families;
        this.auth = auth;
        this.config = config;
        this.sensitiveWords = sensitiveWords;
        this.clock = clock;
    }

    /**
     * 创建家庭：校验配额 → 建家庭 → 建 owner 成员 → 回填 owner_member_id → 插 5 个开关。
     *
     * <p>顺序有讲究：{@code family.owner_member_id} 可空但最终要有值，而成员行需要 family_id，
     * 两者互相依赖，只能先插家庭拿 id、再插成员、最后回填，全程同一事务。
     *
     * <p>配额只数自己创建的家庭（{@code role='owner'}）：被邀请进别人的家庭不占额度，
     * 否则"进了 3 个家庭"就等于"这个人再也建不了家"。
     */
    @Transactional
    public long createFamily(long userId, String name) {
        String trimmed = normalizeFamilyName(name);

        int quota = familyQuota(userId);
        int owned = families.countOwnedFamiliesOfUser(userId);
        if (quota >= 0 && owned >= quota) {
            // 同样是 3008，但两句话要分开：配额 0 是"这个账号压根不许建"（只能被邀请），
            // 配额已满则是"你建过了，先解散一个"。前端照 quotaLimit 会拦在发请求前，
            // 这里是绕过前端直接调接口时的兜底，文案仍要说对人话。
            String message = quota == 0
                    ? "当前账号没有创建家庭的权限，请联系管理员，或让家人邀请你加入"
                    : "你已经创建了 " + owned + " 个家庭，达到上限，请先解散一个再创建";
            throw BizException.forbidden(3008, message);
        }

        long now = clock.millis();
        int maxMembers = intConfig("max_family_members", 20);
        long familyId = families.createFamily(trimmed, maxMembers, now);
        long memberId = families.addMember(familyId, userId, "owner", now);
        families.setOwnerMember(familyId, memberId);
        for (String perm : SWITCHABLE_PERMS) {
            // 新建默认：家长全开；小孩唯独不能改宝宝档案（02 §2），其余四项开。
            // 创建者恒有全部、不参与开关，所以这里的 allowKid 只约束家长/小孩角色。
            boolean allowKid = !"child.edit".equals(perm);
            families.addSwitch(familyId, perm, true, allowKid, now);
        }
        log.info("家庭创建 familyId={} ownerUserId={} 配额 {}/{}", familyId, userId, owned + 1, quota);
        return familyId;
    }

    /**
     * 「我的家庭」：我在哪些家庭里、什么角色、每家有几个宝宝，附带配额。
     *
     * <p>两次查询收工：一次取家庭（含实时成员数），一次取这些家庭的宝宝，然后按 familyId 分组。
     * 不在循环里查宝宝——SQLite 是单写者 + 连接池大小 1，每个往返都变成一次串行等待。
     *
     * <p>不带 `@Transactional`：这是纯读，且两条语句之间的一致性要求很低（家庭与宝宝之间
     * 没有跨表的强约束），开事务反而多一次 BEGIN/COMMIT 的写锁。
     */
    public MyFamiliesView listMyFamilies(long userId) {
        List<MyFamilyView> rows = families.listMyFamilies(userId);
        if (rows.isEmpty()) {
            // 新用户没有家庭：返回空列表 + 配额，前端据此直接进"创建家庭"引导页
            return new MyFamiliesView(List.of(), familyQuota(userId), 0);
        }

        List<Long> familyIds = rows.stream().map(MyFamilyView::familyId).toList();
        Map<Long, List<ChildBrief>> childrenByFamily = new LinkedHashMap<>();
        for (ChildBrief child : families.listChildrenOfFamilies(familyIds)) {
            childrenByFamily.computeIfAbsent(child.familyId(), k -> new ArrayList<>()).add(child);
        }

        List<FamilySummary> summaries = rows.stream()
                .map(row -> new FamilySummary(
                        row.familyId(),
                        row.name(),
                        row.coverUrl(),
                        row.role(),
                        row.status(),
                        // 派生 writable：前端不硬编码状态字符串；frozen 的家庭只能看
                        "active".equals(row.status()),
                        row.memberCount(),
                        row.maxMembers(),
                        List.copyOf(childrenByFamily.getOrDefault(row.familyId(), List.of()))))
                .toList();

        // 配额口径是"自己创建的家庭数"，与列表长度不是一回事——被邀请的家不占额度
        return new MyFamiliesView(summaries, familyQuota(userId), families.countOwnedFamiliesOfUser(userId));
    }

    /**
     * 单个家庭的资料（改名/换封面页回填）。
     *
     * <p>不走 {@link #listMyFamilies}：改名页只需要一个家庭，把全家的宝宝一起查出来
     * 是白读——那一次 JOIN 在"三个家庭、每家三个孩子"时是三倍浪费。
     */
    public FamilyProfile profile(long userId, long familyId) {
        MemberView member = requireMember(familyId, userId, false);
        FamilyProfile row = families.findProfile(familyId)
                .orElseThrow(() -> BizException.notFound(4004, "家庭不存在或你已不在该家庭中"));
        // canEdit 只有用例层知道（要"我是不是创建者" + 家庭是否可写），Store 里恒为 false
        return new FamilyProfile(row.familyId(), row.name(), row.coverFileId(), row.coverUrl(),
                row.status(), member.owner() && member.active());
    }

    /**
     * 改家庭名 + 换封面（仅创建者，且家庭未冻结）。
     *
     * <p><b>整包替换</b>：{@code coverFileId} 传 null 就是清除封面。这与编辑日记的
     * {@code PUT} 同一套语义——半个字段的 {@code PATCH} 会让"没传"和"传了 null"
     * 两种意图无法区分，而封面正好是一个"能不能清空"有歧义的字段。
     *
     * <p>封面必须是<b>这个家庭</b>名下、状态正常的图（通常来自相册里已有的照片）。
     * 不做"上传一张专用封面"：那会多一条上传链路，还要处理换封面时旧文件的回收，
     * 而相册里的照片本来就是用户最想拿来当封面的东西。
     *
     * <p>封面图在日记被删进回收站、又被清理之后会变成悬空引用——读的时候按
     * {@code file_asset.status='normal'} 过滤，前端拿到 null 就画默认底图，
     * 不需要在这里额外维护"清空封面"的逻辑。
     */
    @Transactional
    public FamilyProfile updateProfile(long userId, long familyId, String name, Long coverFileId) {
        MemberView member = requireMember(familyId, userId, true);
        if (!member.owner()) {
            throw BizException.forbidden(3007, "只有家庭创建者可以修改家庭名称与封面");
        }
        String trimmed = normalizeFamilyName(name);
        if (coverFileId != null && !families.isCoverCandidate(familyId, coverFileId)) {
            throw BizException.badRequest(1028, "封面图片不存在或不属于这个家庭");
        }

        // 只有真改了名字才算"改名"。整包提交里前端每次都会把当前名字带上，
        // 只换封面时不该消耗当天的改名次数。
        String currentName = families.findProfile(familyId)
                .orElseThrow(() -> BizException.notFound(4004, "家庭不存在或你已不在该家庭中"))
                .name();
        boolean renaming = !trimmed.equals(currentName);
        long now = clock.millis();
        long dayStart = renaming ? startOfToday() : 0L;
        if (!families.updateProfile(familyId, trimmed, coverFileId, now, dayStart)) {
            // 两个 CAS 都失败成 0 行：先分清是家庭没了，还是今天已经改过名
            if (families.findNameChangedAt(familyId) == null) {
                throw BizException.conflict(5009, "家庭状态已变更，请刷新后重试");
            }
            throw BizException.forbidden(3019, "家庭名称每天只能修改一次，明天再来");
        }
        log.info("家庭资料更新 familyId={} by={} 改名={} 封面={}", familyId, userId,
                renaming, coverFileId == null ? "清除" : coverFileId);
        return profile(userId, familyId);
    }

    private long startOfToday() {
        return LocalDate.now(clock.withZone(ZONE)).atStartOfDay(ZONE).toInstant().toEpochMilli();
    }

    /**
     * 家庭名称归一化：去空格后 1-20 字，并核对本地敏感词表。
     *
     * <p>建家庭与改名共用同一套校验——复制一份的结果是"建的时候拦住、改的时候放过去"。
     *
     * <p><b>为什么不放外部审核</b>：名字短、改动频繁，一次 HTTP 往返换来的"更准"不值那份
     * 账单和延迟；本地词表由配置中心维护，改词不用发版，命中即拒、不进待审态。
     */
    String normalizeFamilyName(String name) {
        String trimmed = name == null ? "" : name.trim();
        if (trimmed.isEmpty() || trimmed.length() > 20) {
            throw BizException.badRequest(1005, "家庭名称需为 1-20 个字");
        }
        // 与昵称共用同一份实现与词表：两处各写一遍的结局一定是改词时漏掉一处
        sensitiveWords.check(trimmed, 1041, "家庭名称");
        return trimmed;
    }

    /**
     * 家庭级鉴权的唯一入口（07 §2.2）。
     *
     * @param writable true 表示这是写操作：家庭进入 frozen/purging 后一律拒绝
     */
    public MemberView requireMember(long familyId, long userId, boolean writable) {
        MemberView member = families.findActiveMember(familyId, userId)
                .orElseThrow(() -> BizException.notFound(4004, "家庭不存在或你已不在该家庭中"));
        if (writable && !member.active()) {
            throw BizException.forbidden(3012, "该家庭已申请删除，仅可查看");
        }
        return member;
    }

    /**
     * 添加宝宝档案。仅创建者可加（不是开关能开的权限）。
     */
    @Transactional
    public long addChild(long userId, long familyId, String name, String gender, String birthday) {
        MemberView member = requireMember(familyId, userId, true);
        if (!member.owner()) {
            throw BizException.forbidden(3007, "只有家庭创建者可以添加宝宝档案");
        }
        String trimmedName = name == null ? "" : name.trim();
        if (trimmedName.isEmpty() || trimmedName.length() > 12) {
            throw BizException.badRequest(1006, "宝宝姓名需为 1-12 个字");
        }
        String normalizedBirthday = normalizeBirthday(birthday);
        String normalizedGender = normalizeGender(gender);
        int birthOrder = families.countChildren(familyId) + 1;

        return families.addChild(familyId, trimmedName, normalizedGender, normalizedBirthday,
                birthOrder, birthOrder, userId, clock.millis());
    }

    public ChildView requireChild(long familyId, long childId) {
        ChildView child = families.findChild(childId)
                .orElseThrow(() -> BizException.notFound(4005, "宝宝档案不存在"));
        // 反查归属：不信任前端同时传的 familyId 和 childId（08 §0.4.1）
        if (child.familyId() != familyId) {
            throw BizException.notFound(4005, "宝宝档案不存在");
        }
        return child;
    }

    /**
     * 写路径上的宝宝校验：待删除的档案只读，连发日记、绑账号都不行。
     *
     * <p>读路径（详情、时间轴、相册）继续用 {@link #requireChild}：7 天里全家人仍要能看到
     * 这个孩子的内容，否则"删除中"只是一句没人能验证的文案。
     *
     * <p>错误码 3020 而不是 3012：后者说的是"家庭在冷静期"，这是"这个宝宝在删除倒计时"，
     * 用户需要分清该去撤销删除还是等家庭那边的处理。
     */
    public ChildView requireChildWritable(long familyId, long childId) {
        ChildView child = requireChild(familyId, childId);
        requireChildNotPending(childId);
        return child;
    }

    /**
     * 只判"这个宝宝是不是待删除"，不要求档案还存在。
     *
     * <p>回收站恢复走这条：那条日记的 {@code child_id} 可能指向一个早已清掉的档案，
     * 此时该报的是日记维度的错误，不该被"宝宝档案不存在"截胡。
     */
    public void requireChildNotPending(long childId) {
        if (families.findChildPendingPurgeAt(childId).isPresent()) {
            throw BizException.forbidden(3020, "这个宝宝正在删除中，期间只能查看");
        }
    }

    /** 家庭开关是否允许该角色执行某操作；创建者不参与开关，恒为 true。 */
    public boolean switchAllows(long familyId, MemberView member, String permCode) {
        if (member.owner()) {
            return true;
        }
        boolean allowed = families.findSwitch(familyId, permCode)
                .map(sw -> "parent".equals(member.role()) ? sw.allowParent() : sw.allowKid())
                .orElse(false);
        return allowed;
    }

    /**
     * 年龄计算留了位置但本期不做：年龄必须按 {@code post_time} 与生日算，且不落库、不缓存。
     * 前端拿到 {@code birthday} 字符串自己算（08 D2 的接口契约）。
     */
    public ChildView child(long childId) {
        return families.findChild(childId)
                .orElseThrow(() -> BizException.notFound(4005, "宝宝档案不存在"));
    }

    private int familyQuota(long userId) {
        String key = auth.hasRole(userId, "ROLE_MEMBER")
                ? "default_family_limit_member"
                : "default_family_limit_normal";
        return intConfig(key, auth.hasRole(userId, "ROLE_MEMBER") ? 3 : 1);
    }

    private int intConfig(String key, int fallback) {
        String raw = config.value(key);
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException ex) {
            log.warn("配置 {} 不是整数：{}，使用默认值 {}", key, raw, fallback);
            return fallback;
        }
    }

    /**
     * 生日归一化：{@code 'YYYY-MM-DD'}，不接受未来日期。
     *
     * <p>包级可见（不是 private）：宝宝档案的编辑与新增必须是同一套校验，
     * 复制一份到 {@code ChildProfileService} 的结果是"新增时拦住、编辑时放过去"。
     */
    static String normalizeBirthday(String birthday) {
        if (birthday == null || birthday.isBlank()) {
            throw BizException.badRequest(1007, "请填写宝宝生日");
        }
        String value = birthday.trim();
        try {
            LocalDate date = LocalDate.parse(value);
            if (date.isAfter(LocalDate.now())) {
                throw BizException.badRequest(1007, "生日不能晚于今天");
            }
        } catch (DateTimeParseException ex) {
            throw BizException.badRequest(1007, "生日格式应为 YYYY-MM-DD");
        }
        return value;
    }

    /** 性别归一化：只认 {@code male} / {@code female}，其余（含 null）一律 {@code unknown}。 */
    static String normalizeGender(String gender) {
        if (gender == null || gender.isBlank()) {
            return "unknown";
        }
        String value = gender.trim().toLowerCase();
        return switch (value) {
            case "male", "female" -> value;
            default -> "unknown";
        };
    }
}
