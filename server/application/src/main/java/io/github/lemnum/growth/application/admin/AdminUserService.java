package io.github.lemnum.growth.application.admin;

import io.github.lemnum.growth.application.auth.AccessPolicy;
import io.github.lemnum.growth.application.error.BizException;
import io.github.lemnum.growth.application.model.Views.AdminOverviewView;
import io.github.lemnum.growth.application.model.Views.AdminUserDetailView;
import io.github.lemnum.growth.application.model.Views.AdminUserPage;
import io.github.lemnum.growth.application.model.Views.AdminUserRow;
import io.github.lemnum.growth.application.port.AdminUserStore;
import io.github.lemnum.growth.application.port.AuthStore;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 管理端：概览、用户查询、账号启停、角色分配。
 *
 * <p><b>三条硬规则</b>，每一条都对应一种"把自己锁在门外"的事故：
 * <ol>
 *   <li>不能停用自己——一次误点，这个账号立刻 401，而拦住他的正是他自己</li>
 *   <li>不能让最后一个 active 管理员失去 {@code ROLE_ADMIN}，也不能停用他——
 *       之后没有任何人能再授权，只能进库手改</li>
 *   <li>角色分配是全量替换而非增删——增量会让"这个账号有哪些角色"出现中间态，
 *       而中间态就是越权窗口</li>
 * </ol>
 *
 * <p>这三条都在事务内用库里的实时数字判断，不用前端传来的 {@code lastAdmin}：
 * 那个值只用来把按钮画灰，随时可能因为别人同时操作而过期。
 *
 * <p>鉴权走 {@link AccessPolicy}：每个对外方法声明自己需要的系统权限码，
 * 管理员靠 {@code is_super} 在第一步就放行。方法内部的"取详情"走不带鉴权的私有实现，
 * 否则只授了 {@code user.disable} 的角色会在"停用成功后再取详情"那一步被 {@code user.view} 拦住。
 */
@Service
public class AdminUserService {

    private static final Logger log = LoggerFactory.getLogger(AdminUserService.class);

    private static final String ROLE_ADMIN = "ROLE_ADMIN";

    /** 端点 → 权限码。写成常量是为了让"这个接口要什么权限"能一眼扫出来。 */
    private static final String PERM_OVERVIEW = "admin.overview";
    private static final String PERM_USER_VIEW = "user.view";
    private static final String PERM_USER_DISABLE = "user.disable";
    private static final String PERM_USER_ROLE_ASSIGN = "user.role.assign";

    /** 状态取值：账号只在这两种之间由管理员切换。{@code pending} 是"等首登激活"，不在这里改。 */
    private static final String STATUS_ACTIVE = "active";
    private static final String STATUS_DISABLED = "disabled";
    private static final Set<String> MUTABLE_STATUS = Set.of(STATUS_ACTIVE, STATUS_DISABLED);

    private static final int PAGE_SIZE_DEFAULT = 20;
    private static final int PAGE_SIZE_MAX = 50;
    private static final int KEYWORD_MAX = 40;

    private final AdminUserStore users;
    private final AuthStore auth;
    private final AccessPolicy access;
    private final AdminAuditService audit;
    private final Clock clock;

    public AdminUserService(AdminUserStore users, AuthStore auth, AccessPolicy access,
                            AdminAuditService audit, Clock clock) {
        this.users = users;
        this.auth = auth;
        this.access = access;
        this.audit = audit;
        this.clock = clock;
    }

    /**
     * 概览。
     *
     * <p>"今天"按服务器时区算，而不是 UTC：运营看到的"今日短信量"必须和他们的工作日对齐，
     * 用 UTC 会让每天早上 8 点前的量记到前一天。
     */
    public AdminOverviewView overview(long operatorId) {
        access.require(operatorId, PERM_OVERVIEW);
        ZoneId zone = ZoneId.systemDefault();
        long sinceToday = Instant.now(clock).atZone(zone).toLocalDate()
                .atStartOfDay(zone).toInstant().toEpochMilli();
        return users.overview(sinceToday);
    }

    /** 用户列表。{@code status} 为空表示全部；{@code keyword} 匹配用户名/昵称/手机号。 */
    public AdminUserPage list(long operatorId, String keyword, String status, int page, int pageSize) {
        access.require(operatorId, PERM_USER_VIEW);
        String kw = normalizeKeyword(keyword);
        String st = normalizeStatusFilter(status);
        int p = Math.max(1, page);
        int size = pageSize <= 0 ? PAGE_SIZE_DEFAULT : Math.min(PAGE_SIZE_MAX, pageSize);
        long total = users.count(kw, st);
        List<AdminUserRow> items = users.list(kw, st, (p - 1) * size, size, operatorId);
        return new AdminUserPage(total, p, size, items);
    }

    public AdminUserDetailView detail(long operatorId, long userId) {
        access.require(operatorId, PERM_USER_VIEW);
        return detailOf(operatorId, userId);
    }

    /**
     * 启停账号。
     *
     * <p>幂等：目标状态与当前一致时直接返回详情，不写审计也不报错。
     * 重复点两下不该产生两条"停用"记录——那会让审计看起来像发生了两次。
     */
    @Transactional
    public AdminUserDetailView changeStatus(long operatorId, long userId, String status) {
        access.require(operatorId, PERM_USER_DISABLE);
        String target = normalizeTargetStatus(status);

        String before = users.findStatus(userId)
                .orElseThrow(() -> BizException.notFound(4010, "用户不存在"));
        if (before.equals(target)) {
            return detailOf(operatorId, userId);
        }

        if (STATUS_DISABLED.equals(target)) {
            if (userId == operatorId) {
                throw BizException.forbidden(3017, "不能停用自己");
            }
            // 停用的是最后一个 active 管理员 → 之后没人能再解禁
            if (users.hasRole(userId, ROLE_ADMIN) && STATUS_ACTIVE.equals(before)
                    && users.countActiveAdmins() <= 1) {
                throw BizException.forbidden(3018, "这是最后一个管理员，停用后没人能管理系统");
            }
        }

        if (!users.updateStatus(userId, target, clock.millis())) {
            // 并发下别人刚改过：读最新状态，一致就当成功
            String now = users.findStatus(userId).orElse("");
            if (!now.equals(target)) {
                throw BizException.conflict(5014, "账号状态刚被其他人改过，请刷新后重试");
            }
            return detailOf(operatorId, userId);
        }

        if (STATUS_DISABLED.equals(target)) {
            // 只改 status 已经能拦住下一个请求（拦截器每次都比对），但解禁后旧 token 会"复活"。
            // 对"账号被盗"这种场景，复活是不能接受的：递增版本号让所有旧会话永久作废，
            // 解禁之后必须重新登录。
            auth.bumpTokenVersion(userId);
        }

        String username = users.findUsername(userId);
        audit.record(operatorId, AdminAuditService.TARGET_USER, userId, "user.status.update",
                "{\"status\":\"" + before + "\"}", "{\"status\":\"" + target + "\"}");
        log.info("管理员改账号状态 operator={} userId={} {} -> {}", operatorId, userId, before, target);

        return detailOf(operatorId, userId);
    }

    /**
     * 全量替换角色。
     *
     * <p>传空数组等于"这个账号没有任何角色"，直接拒绝：没有角色的账号在小程序里
     * 什么也做不了，却还能登录——那是比停用更隐蔽的坏状态。
     */
    @Transactional
    public AdminUserDetailView setRoles(long operatorId, long userId, List<String> roleCodes) {
        access.require(operatorId, PERM_USER_ROLE_ASSIGN);

        List<String> before = users.findRoleCodes(userId);
        if (users.findStatus(userId).isEmpty()) {
            throw BizException.notFound(4010, "用户不存在");
        }

        Set<String> wanted = new LinkedHashSet<>();
        if (roleCodes != null) {
            for (String raw : roleCodes) {
                if (raw == null || raw.isBlank()) {
                    continue;
                }
                String code = raw.trim().toUpperCase();
                if (!users.allRoleCodes().contains(code)) {
                    throw BizException.badRequest(1040, "角色不存在：" + raw);
                }
                wanted.add(code);
            }
        }
        if (wanted.isEmpty()) {
            throw BizException.badRequest(1040, "至少要给这个账号留一个角色");
        }

        // 自己交出管理员权限 = 自己把自己锁在门外，与"停用自己"同一类事故
        if (userId == operatorId && before.contains(ROLE_ADMIN) && !wanted.contains(ROLE_ADMIN)) {
            throw BizException.forbidden(3017, "不能取消自己的管理员角色");
        }
        // 别人是最后一个 active 管理员，且这次要拿走他的 ADMIN
        if (users.hasRole(userId, ROLE_ADMIN) && STATUS_ACTIVE.equals(users.findStatus(userId).orElse(""))
                && !wanted.contains(ROLE_ADMIN) && users.countActiveAdmins() <= 1) {
            throw BizException.forbidden(3018, "这是最后一个管理员，取消后没人能管理系统");
        }

        if (new ArrayList<>(wanted).equals(before)) {
            return detailOf(operatorId, userId);
        }

        List<Long> roleIds = new ArrayList<>(wanted.size());
        for (String code : wanted) {
            roleIds.add(users.findRoleId(code)
                    .orElseThrow(() -> BizException.badRequest(1040, "角色不存在：" + code)));
        }
        users.replaceRoles(userId, roleIds, operatorId, clock.millis());

        audit.record(operatorId, AdminAuditService.TARGET_USER, userId, "user.role.update",
                toJsonArray(before), toJsonArray(new ArrayList<>(wanted)));
        log.info("管理员改角色 operator={} userId={} {} -> {}", operatorId, userId, before, wanted);

        return detailOf(operatorId, userId);
    }

    // ------------------------------------------------------------------ 内部

    /**
     * 取详情，<b>不再鉴权</b>。
     *
     * <p>只给已经通过鉴权的对外方法在收尾时调用：{@code changeStatus} 要求 {@code user.disable}，
     * 若它在返回前调 {@link #detail} 就会额外要求 {@code user.view}——一个只授了"能停用"
     * 的角色会在成功之后拿到 403，看起来像"停用成功但页面报错"。
     */
    private AdminUserDetailView detailOf(long operatorId, long userId) {
        return users.find(userId, operatorId)
                .orElseThrow(() -> BizException.notFound(4010, "用户不存在"));
    }

    private String normalizeKeyword(String keyword) {
        if (keyword == null) {
            return null;
        }
        String kw = keyword.trim();
        if (kw.isEmpty()) {
            return null;
        }
        // 超长关键词没有意义，还会让 LIKE 变慢；截断而不是报错，因为它是搜索框
        return kw.length() > KEYWORD_MAX ? kw.substring(0, KEYWORD_MAX) : kw;
    }

    /** 列表筛选：空 = 全部；只接受库里的三种状态，别的一律当"不过滤"而不是报错。 */
    private String normalizeStatusFilter(String status) {
        if (status == null || status.isBlank()) {
            return null;
        }
        String st = status.trim().toLowerCase();
        return List.of(STATUS_ACTIVE, STATUS_DISABLED, "pending").contains(st) ? st : null;
    }

    private String normalizeTargetStatus(String status) {
        if (status == null || status.isBlank()) {
            throw BizException.badRequest(1039, "状态只能是 active 或 disabled");
        }
        String st = status.trim().toLowerCase();
        if (!MUTABLE_STATUS.contains(st)) {
            throw BizException.badRequest(1039, "状态只能是 active 或 disabled");
        }
        return st;
    }

    private String toJsonArray(List<String> codes) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < codes.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append('"').append(codes.get(i)).append('"');
        }
        return sb.append(']').toString();
    }
}
