package io.github.lemnum.growth.application.family;

import io.github.lemnum.growth.application.auth.AccessPolicy;
import io.github.lemnum.growth.application.error.BizException;
import io.github.lemnum.growth.application.model.Views.ChildBrief;
import io.github.lemnum.growth.application.model.Views.ChildView;
import io.github.lemnum.growth.application.model.Views.FamilyCapabilities;
import io.github.lemnum.growth.application.model.Views.FamilyProfile;
import io.github.lemnum.growth.application.model.Views.FamilyRolePermissionRow;
import io.github.lemnum.growth.application.model.Views.FamilySummary;
import io.github.lemnum.growth.application.model.Views.MemberView;
import io.github.lemnum.growth.application.model.Views.MyFamiliesView;
import io.github.lemnum.growth.application.model.Views.MyFamilyView;
import io.github.lemnum.growth.application.port.FamilyStore;
import io.github.lemnum.growth.application.port.SystemConfigPort;
import io.github.lemnum.growth.application.vaccination.VaccinationInitializer;
import io.github.lemnum.growth.application.config.SensitiveWordGuard;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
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
     * 家庭内可配置的 8 项权限。
     *
     * <p>这份清单是<b>配置页渲染与入参校验</b>的唯一来源：不在其中的 perm_code 一律 400，
     * 而不是静默忽略——静默忽略会让前端以为"改了但没生效"是后端 bug。
     *
     * <p>它<b>不决定</b>谁能做什么：判定只读 {@code family_role_permission}（见 {@link #switchAllows}）。
     * 两者的关系是"可配置的范围"与"配置出来的结果"，混用就会变成两套权限来源。
     */
    public static final List<String> SWITCHABLE_PERMS = List.of(
            "child.edit", "growth.edit", "vaccine.edit", "diary.post", "diary.comment", "diary.like",
            "diary.delete.own", "comment.delete.own");

    /** 改名频率按东八区自然日算，和审核配额同一条日界线（容器里通常是 UTC）。 */
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    private final FamilyStore families;
    private final AccessPolicy access;
    private final SystemConfigPort config;
    private final SensitiveWordGuard sensitiveWords;
    private final Clock clock;

    /**
     * 建档时物化接种计划。
     *
     * <p>注入的是 initializer 而不是 {@code VaccinationService}：那个服务反向依赖本类做成员校验，
     * 互相注入就是构造器环。initializer 只要目录与接种表，方向是单向的。
     */
    private final VaccinationInitializer vaccinations;

    public FamilyService(FamilyStore families, AccessPolicy access, SystemConfigPort config,
                         SensitiveWordGuard sensitiveWords, VaccinationInitializer vaccinations,
                         Clock clock) {
        this.families = families;
        this.access = access;
        this.config = config;
        this.sensitiveWords = sensitiveWords;
        this.vaccinations = vaccinations;
        this.clock = clock;
    }

    /**
     * 创建家庭：校验配额 → 建家庭 → 建 owner 成员 → 回填 owner_member_id → 插 5 个开关。
     *
     * <p>顺序有讲究：{@code family.owner_member_id} 可空但最终要有值，而成员行需要 family_id，
     * 两者互相依赖，只能先插家庭拿 id、再插成员、最后回填，全程同一事务。
     *
     * <p>配额只数自己创建的家庭（{@code family.owner_member_id = 我}）：被邀请进别人的家庭不占额度，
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
        // 成员行的 role 是 parent 而不是 owner：创建者身份记在 family.owner_member_id 上，
        // role 只表达权限档位。写成 'owner' 就又是两份事实，转让时得同时改两处、还得靠两步 CAS 兜。
        long memberId = families.addMember(familyId, userId, "parent", null, now);
        families.setOwnerMember(familyId, memberId);
        // 角色与权限都从模板整份拷贝（3 + 21 行），两条 INSERT ... SELECT，应用层不循环。
        // 拷 0 行说明模板被删空：那样建出来的家庭除了创建者短路之外谁都动不了，
        // 宁可整体失败，也不要留下一个"看着正常、实际发不了日记"的家庭。
        int copied = families.copyRoleTemplates(familyId, now, userId);
        if (copied == 0) {
            throw new BizException(500, 9001, "家庭角色模板缺失，请联系管理员");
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

        // 能力集：一次取回这些家庭的全部格子，再按"我在这家是什么角色"挑一行算。
        // 逐家调 switchAllows 是 7 × N 次往返——SQLite 单写者、连接池大小 1，每个往返都在排队。
        Map<Long, Map<String, Boolean>> cellsByFamily = new HashMap<>();
        for (FamilyRolePermissionRow cell : families.findRolePermissionsOfFamilies(familyIds)) {
            cellsByFamily.computeIfAbsent(cell.familyId(), k -> new HashMap<>())
                    .put(cell.roleCode() + "|" + cell.permCode(), cell.allow());
        }
        Map<String, Boolean> template = templatePermissions();

        List<FamilySummary> summaries = rows.stream()
                .map(row -> new FamilySummary(
                        row.familyId(),
                        row.name(),
                        row.coverUrl(),
                        row.role(),
                        row.isOwner(),
                        row.status(),
                        // 派生 writable：前端不硬编码状态字符串；frozen 的家庭只能看
                        "active".equals(row.status()),
                        row.memberCount(),
                        row.maxMembers(),
                        capabilitiesOf(row, cellsByFamily.get(row.familyId()), template),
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
     * <p>封面必须是<b>这个家庭</b>名下、状态正常的图：可以来自日记相册，也可以是
     * 直接上传还没绑过日记的图。传别人的 {@code fileId} 报 {@code 400/1028}。
     *
     * <p>封面图在日记被删进回收站、又被清理之后会变成悬空引用——读的时候按
     * {@code file_asset.status='normal'} 过滤，前端拿到 null 就画默认底图，
     * 不需要在这里额外维护"清空封面"的逻辑。
     */
    public FamilyProfile updateProfile(long userId, long familyId, String name, Long coverFileId) {
        MemberView member = requireMember(familyId, userId, true);
        if (!member.owner()) {
            throw BizException.forbidden(3007, "只有家庭创建者可以修改家庭名称与封面");
        }
        String trimmed = normalizeFamilyName(name);
        if (coverFileId != null && !families.isCoverCandidate(familyId, coverFileId)) {
            throw BizException.badRequest(1028, "封面图片不存在或不属于这个家庭");
        }

        FamilyProfile current = families.findProfile(familyId)
                .orElseThrow(() -> BizException.notFound(4004, "家庭不存在或你已不在该家庭中"));
        // 封面在上传时就已经同步审过（purpose=profile），这里只校验归属与状态，不再重复送审。
        // 从相册挑的图也是已审过的日记图——重复审核既多花一次钱，也会让"只改名"受额度影响。

        // 只有真改了名字才算"改名"。整包提交里前端每次都会把当前名字带上，
        // 只换封面时不该消耗当天的改名次数。
        boolean renaming = !trimmed.equals(current.name());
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
     *
     * <p>档案插进去之后<b>必须立刻物化接种计划</b>：接种表是"打开就要有东西"的功能，
     * 空表等于功能没上线（设计稿 §7 遗留第 1 条）。这一步放在同一事务里，写失败就整体回滚。
     *
     * <p>物化失败不回滚整件事的场景只有一个：目录为空（种子没进去）。那种情况下
     * 强行使建档失败，用户得到的错误与"疫苗"毫无关系，反而不知道该找谁。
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

        long childId = families.addChild(familyId, trimmedName, normalizedGender, normalizedBirthday,
                birthOrder, birthOrder, userId, clock.millis());

        // 返回值不用管：写入行数只进日志与测试。没写进去（目录为空）也不算建档失败
        vaccinations.initialize(familyId, childId, userId);
        return childId;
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
     * 家庭的有效宝宝列表（含待删除的，按家庭展示顺序 {@code sort_order, id}）。
     *
     * <p>发/编辑日记校验多宝宝关联时用它一次取全：每个宝宝逐个 {@link #requireChild} 会变成
     * N 次往返，而且还要自己再排一次序。
     */
    public List<ChildBrief> listChildren(long familyId) {
        return families.listChildrenOfFamilies(List.of(familyId));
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

    /** 该宝宝是否处于待删除期（不抛异常版，供多宝宝关联里挑可用宝宝）。 */
    public boolean isChildPending(long childId) {
        return families.findChildPendingPurgeAt(childId).isPresent();
    }

    /**
     * 家庭权限判定的唯一入口。
     *
     * <p>顺序：
     * <ol>
     *   <li><b>创建者短路</b>：不查任何表。所以他自己关掉"家长·发日记"也照样能发——配置页那句
     *       「创建者始终拥有全部权限」说的就是这条。</li>
     *   <li><b>读本家庭的格子</b>（正常路径）。那条 SQL 同时 JOIN {@code family_role}，
     *       顺带挡住"role 不在本家庭角色表里"的脏值。</li>
     *   <li><b>兜底读模板</b>：只在某格被外力删掉时命中，命中即告警。它让故障降级成
     *       "按模板算"而不是"突然 403"，但<b>它不是正常路径</b>——若当成正常路径用，
     *       没改过的格子会跟着模板变，等于管理员改模板追溯了所有老家庭。</li>
     *   <li>都没有 → 拒绝。</li>
     * </ol>
     *
     * <p><b>绝不能写成"不是 parent 就按 kid 算"的二元折叠</b>：加入亲友之后，那样写会让亲友
     * 继承 kid 的权限集（{@code diary.post} 默认是开的），于是亲友能发日记——不报错、不抛异常，
     * 现有 E2E 也测不出来。这是本次改造里唯一"错了会静默越权"的点。
     */
    public boolean switchAllows(long familyId, MemberView member, String permCode) {
        if (member.owner()) {
            return true;
        }
        Optional<Boolean> granted = families.findRolePermission(familyId, member.role(), permCode);
        if (granted.isPresent()) {
            return granted.get();
        }
        boolean fromTemplate = families.findTemplatePermission(member.role(), permCode).orElse(false);
        log.warn("家庭权限缺行，按模板兜底 familyId={} role={} perm={} allow={}",
                familyId, member.role(), permCode, fromTemplate);
        return fromTemplate;
    }

    /**
     * 年龄计算留了位置但本期不做：年龄必须按 {@code post_time} 与生日算，且不落库、不缓存。
     * 前端拿到 {@code birthday} 字符串自己算（08 D2 的接口契约）。
     */
    public ChildView child(long childId) {
        return families.findChild(childId)
                .orElseThrow(() -> BizException.notFound(4005, "宝宝档案不存在"));
    }

    /**
     * 一个家庭的能力集。
     *
     * <p>判定顺序与 {@link #switchAllows} 逐条对齐：创建者短路 → 读本家庭格子 → 缺格时按模板兜底 → 否则关。
     * 两处必须同序，否则会出现"按钮亮着、点了 403"或反过来"能点但灰着"——用户分不清是谁的错。
     *
     * <p>不一致的代价是可测的：能力集只画按钮，真正的拦截仍在各接口的 {@code switchAllows}。
     * 所以这里宁可按同一条链算得慢一点，也不要为了省一次查询而自成一套。
     */
    private FamilyCapabilities capabilitiesOf(MyFamilyView row,
                                             Map<String, Boolean> cells,
                                             Map<String, Boolean> template) {
        if (row.isOwner()) {
            return FamilyCapabilities.all();
        }
        String prefix = row.role() + "|";
        Map<String, Boolean> allow = new HashMap<>(SWITCHABLE_PERMS.size());
        int missing = 0;
        for (String perm : SWITCHABLE_PERMS) {
            String key = prefix + perm;
            Boolean value = cells == null ? null : cells.get(key);
            if (value == null) {
                value = template.get(key);
                missing++;
            }
            allow.put(perm, value != null && value);
        }
        if (missing > 0) {
            // 一次汇总一行：逐格告警会在"21 格全缺"时刷出 21 行，等于把真正的异常淹没
            log.warn("家庭权限缺格，按模板兜底 familyId={} role={} 缺 {} 格",
                    row.familyId(), row.role(), missing);
        }
        return new FamilyCapabilities(
                allow.getOrDefault("child.edit", false),
                allow.getOrDefault("growth.edit", false),
                allow.getOrDefault("vaccine.edit", false),
                allow.getOrDefault("diary.post", false),
                allow.getOrDefault("diary.comment", false),
                allow.getOrDefault("diary.like", false),
                allow.getOrDefault("diary.delete.own", false),
                allow.getOrDefault("comment.delete.own", false));
    }

    /** 模板格子铺成 {@code role|perm} 索引。21 行一次取回，不逐格回查。 */
    private Map<String, Boolean> templatePermissions() {
        Map<String, Boolean> map = new HashMap<>();
        for (io.github.lemnum.growth.application.model.Views.RolePermissionView row : families.listTemplatePermissions()) {
            map.put(row.roleCode() + "|" + row.permCode(), row.allow());
        }
        return map;
    }

    /**
     * 家庭配额档位：会员一档、其余一档。
     *
     * <p>这是<b>业务规则</b>（决定给你几个家庭），不是接口鉴权——但它同样需要"这个人是不是会员"，
     * 所以走同一个 {@link AccessPolicy}，只是用 {@code allows} 而不是 {@code require}。
     * 会员身份将来若改成按权限点授予，这里一行都不用改。
     */
    private int familyQuota(long userId) {
        boolean member = access.allows(userId, "ROLE_MEMBER");
        String key = member ? "default_family_limit_member" : "default_family_limit_normal";
        return intConfig(key, member ? 3 : 1);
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
