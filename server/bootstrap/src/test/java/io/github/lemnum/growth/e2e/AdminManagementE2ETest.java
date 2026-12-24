package io.github.lemnum.growth.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import com.jayway.jsonpath.JsonPath;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 管理员专区（V1 完整版）：概览、用户管理、系统配置、审计。
 *
 * <p>这组用例守的规则，每一条都对应一种"把自己锁在门外"或"改了没留痕"的事故：
 * <ol>
 *   <li>非管理员访问管理端一律 {@code 403/3021}——权限在用例层判，不靠路径前缀；
 *       管理端走系统级 {@code AccessPolicy}，用系统级无权限码 3021，
 *       与家庭域"你不是创建者/作者"的 3007 分开（docs/12 §2.3）</li>
 *   <li>禁用账号<b>当场生效</b>，且递增会话版本号：解禁后旧 token 也不复活，必须重新登录</li>
 *   <li>不能停用自己、不能取消自己的管理员角色（{@code 3017}）</li>
 *   <li>角色分配是全量替换，空集合与未知角色都被拒（{@code 1040}）</li>
 *   <li>配置只放行白名单，越界/非整数/未知键一律 {@code 1039}，且值域下限挡住
 *       "把回收站天数改成 0，清理任务把刚传的图删掉"</li>
 *   <li>每一次状态/角色/配置变更都落一条 {@code sys_admin_log}</li>
 * </ol>
 *
 * <p>「最后一个管理员」还有一条并发兜底（{@code 3018}）：两个管理员同时互相降级，
 * 各自读到的 {@code countActiveAdmins()} 都是 2，单靠"不降自己"拦不住。
 * 那条分支在串行的 E2E 里造不出来（操作者自己必然是 active 管理员，所以目标不可能是最后一个），
 * 只能靠代码审查守——真实并发下的表现由 {@code countActiveAdmins()} 的实时查询保证。
 */
class AdminManagementE2ETest extends E2eSupport {

    /** 号段 1333000xxx 归本类独占（见 E2eSupport 里的号段登记表）。 */
    private static final String ADMIN_PHONE = "13330000001";
    private static final String USER_A_PHONE = "13330000002";
    private static final String USER_B_PHONE = "13330000003";
    private static final String USER_C_PHONE = "13330000004";

    /**
     * 配置是全局状态：改了不还原，后面跑的类会拿到 15 天回收站、或者只有 code 的邀请载体。
     */
    /**
     * 短信频控是全局状态，而本类在一个 JVM 里建十几个账号：
     * 同一号码 60 秒内第二次发码会 {@code 429/6001}，24 小时内第 6 次会 {@code 429/6002}。
     * 这里把间隔压到 0、日上限抬高，只为本类用例能连续造账号——频控本身由专门的用例覆盖。
     */
    @org.junit.jupiter.api.BeforeEach
    void relaxSmsThrottle() {
        jdbc.update("UPDATE system_config SET config_value = '0' WHERE config_key = 'sms_interval_seconds'");
        jdbc.update("UPDATE system_config SET config_value = '100' WHERE config_key = 'sms_daily_per_phone'");
    }

    @AfterEach
    void restoreConfig() {
        jdbc.update("UPDATE system_config SET config_value = '30' WHERE config_key = 'file_retention_days'");
        jdbc.update("UPDATE system_config SET config_value = 'code,phone' "
                + "WHERE config_key = 'registration_invite_channels'");
        jdbc.update("UPDATE system_config SET config_value = 'false' WHERE config_key = 'registration_open'");
        jdbc.update("UPDATE system_config SET config_value = '60' WHERE config_key = 'sms_interval_seconds'");
        jdbc.update("UPDATE system_config SET config_value = '5' WHERE config_key = 'sms_daily_per_phone'");
        // 家庭角色默认模板也是全局状态：改完必须还原，否则后面的类建出来的家庭会继承被改过的默认权限
        jdbc.update("UPDATE family_role_template_permission SET allow = 0 "
                + "WHERE role_code = 'kid' AND perm_code = 'growth.edit'");
    }

    @Test
    @DisplayName("非管理员进不了管理端：概览、用户列表、改配置全部 3021")
    void nonAdminIsBlocked() throws Exception {
        String normal = login("am-normal", USER_A_PHONE);

        // 必须带上普通用户的 token：不带 token 得到的是 401/2001（拦截器先拦未登录），
        // 那就测不到"已登录但没权限"这层
        assertThat(codeOf(expectAs(get("/api/admin/overview"), 403, null, normal))).isEqualTo(3021);
        assertThat(codeOf(expectAs(get("/api/admin/users"), 403, null, normal))).isEqualTo(3021);
        assertThat(codeOf(expectAs(get("/api/admin/config"), 403, null, normal))).isEqualTo(3021);
        assertThat(codeOf(expectAs(get("/api/admin/audit-logs"), 403, null, normal))).isEqualTo(3021);
        assertThat(codeOf(expectAs(put("/api/admin/config"), 403,
                "{\"key\":\"file_retention_days\",\"value\":\"30\"}", normal))).isEqualTo(3021);
        assertThat(codeOf(expectAs(get("/api/admin/family-role-defaults"), 403, null, normal)))
                .isEqualTo(3021);
        assertThat(codeOf(expectAs(put("/api/admin/family-role-defaults"), 403,
                "{\"permissions\":[{\"roleCode\":\"kid\",\"permCode\":\"growth.edit\",\"allow\":true}]}",
                normal))).isEqualTo(3021);

        // 普通账号自己不受影响：它只是被管理端挡住，不是被停用
        assertThat(JsonPath.<Boolean>read(callAuth(get("/api/me"), normal, null), "$.data.isAdmin"))
                .isFalse();
    }

    @Test
    @DisplayName("概览给出真实数字：用户数随注册增长，家庭数随创建增长")
    void overviewCounts() throws Exception {
        String admin = adminToken();

        long usersBefore = JsonPath.<Number>read(
                callAuth(get("/api/admin/overview"), admin, null), "$.data.userCount").longValue();
        long familiesBefore = JsonPath.<Number>read(
                callAuth(get("/api/admin/overview"), admin, null), "$.data.familyCount").longValue();

        String user = login("am-overview", USER_B_PHONE);
        createFamily(user, "概览家庭");

        String after = callAuth(get("/api/admin/overview"), admin, null);
        assertThat(JsonPath.<Number>read(after, "$.data.userCount").longValue())
                .isGreaterThan(usersBefore);
        assertThat(JsonPath.<Number>read(after, "$.data.familyCount").longValue())
                .isGreaterThan(familiesBefore);
        // 今天刚建的两个账号都该计入 todayNewUsers（测试库的 registered_at 是当前时间）
        assertThat(JsonPath.<Number>read(after, "$.data.todayNewUsers").longValue())
                .isGreaterThanOrEqualTo(2);
        // 短信只数成功的：登录走了一次真实验证码，成功数至少 2
        assertThat(JsonPath.<Number>read(after, "$.data.todaySmsCount").longValue())
                .isGreaterThanOrEqualTo(2);
    }

    @Test
    @DisplayName("用户列表：按用户名/手机号搜索、按状态过滤、分页与 total 一致")
    void listAndSearch() throws Exception {
        String admin = adminToken();
        String a = login("am-list-a", USER_A_PHONE);
        long aId = userIdOf(a);

        // 按用户名搜索。注意用户名是注册时生成的 user_xxxxxxxx，不是 openid——
        // 用 openid 当关键词什么也搜不到，且看起来像"搜索坏了"
        String username = JsonPath.read(callAuth(get("/api/me"), a, null), "$.data.username");
        Map<String, Object> byName = firstItem(
                callAuth(get("/api/admin/users").param("keyword", username), admin, null));
        assertThat(((Number) byName.get("id")).longValue()).isEqualTo(aId);

        // 按手机号搜索
        Map<String, Object> byPhone = firstItem(
                callAuth(get("/api/admin/users").param("keyword", USER_A_PHONE), admin, null));
        assertThat(((Number) byPhone.get("id")).longValue()).isEqualTo(aId);
        assertThat(byPhone.get("phone")).isEqualTo(USER_A_PHONE);

        // 分页：pageSize=1 时本页只有 1 条，total 至少是 2（admin + a）
        String paged = callAuth(get("/api/admin/users")
                .param("page", "1").param("pageSize", "1"), admin, null);
        assertThat(JsonPath.<List<Object>>read(paged, "$.data.items").size()).isEqualTo(1);
        assertThat(JsonPath.<Number>read(paged, "$.data.total").longValue())
                .isGreaterThanOrEqualTo(2);

        // 状态过滤：pending 不该混进 active 的列表
        String activeOnly = callAuth(get("/api/admin/users").param("status", "active"), admin, null);
        List<Map<String, Object>> items = JsonPath.read(activeOnly, "$.data.items");
        assertThat(items).allMatch(row -> "active".equals(row.get("status")));

        // 预览手机号不可见：账号是密码建的、没绑手机号时 phone 为 null，不该出现空字符串
        assertThat(byPhone.get("hasPassword")).isEqualTo(Boolean.FALSE);
    }

    @Test
    @DisplayName("禁用当场踢下线，解禁后旧 token 也不复活（版本号递增）")
    void disableKicksSessionForGood() throws Exception {
        String admin = adminToken();
        long adminId = userIdOf(admin);
        String victim = login("am-victim", USER_C_PHONE);
        long victimId = userIdOf(victim);

        // 禁用
        String disabled = callAuth(patch("/api/admin/users/" + victimId + "/status"),
                admin, "{\"status\":\"disabled\"}");
        assertThat(JsonPath.<String>read(disabled, "$.data.status")).isEqualTo("disabled");

        // 下一个请求立刻 401：不是"等 token 过期"。
        // 业务码 2001 来自 requireActive 的第一道判断（status=disabled），
        // 此时版本号虽然也被递增了，但状态判断先命中——两件事同时生效，看到的是更直接的那个。
        assertThat(codeOf(expectAs(get("/api/me"), 401, null, victim))).isEqualTo(2001);

        // 解禁
        String enabled = callAuth(patch("/api/admin/users/" + victimId + "/status"),
                admin, "{\"status\":\"active\"}");
        assertThat(JsonPath.<String>read(enabled, "$.data.status")).isEqualTo("active");

        // 关键：解禁不等于复活。状态已经回到 active，但旧 token 的版本号仍落后，
        // 这一次拦它的是 requireActive 的第二道判断（2003）。
        // 只改 status 不递增版本号的话，这里会直接 200——「禁用-解禁」就成了一键复活。
        assertThat(codeOf(expectAs(get("/api/me"), 401, null, victim))).isEqualTo(2003);

        String again = login("am-victim", USER_C_PHONE);
        assertThat(userIdOf(again)).isEqualTo(victimId);
        assertThat(adminId).isNotEqualTo(victimId);
    }

    @Test
    @DisplayName("不能停用自己、不能取消自己的管理员角色")
    void cannotLockYourselfOut() throws Exception {
        String admin = adminToken();
        long adminId = userIdOf(admin);

        String disableSelf = expectAs(patch("/api/admin/users/" + adminId + "/status"),
                403, "{\"status\":\"disabled\"}", admin);
        assertThat(codeOf(disableSelf)).isEqualTo(3017);

        String dropOwnRole = expectAs(put("/api/admin/users/" + adminId + "/roles"),
                403, "{\"roleCodes\":[\"ROLE_NORMAL\"]}", admin);
        assertThat(codeOf(dropOwnRole)).isEqualTo(3017);

        // 两次都被拦之后，这个账号还是好的
        assertThat(JsonPath.<Boolean>read(callAuth(get("/api/me"), admin, null), "$.data.isAdmin"))
                .isTrue();
    }

    @Test
    @DisplayName("角色分配立即生效；空集合与未知角色被拒")
    void roleAssignment() throws Exception {
        String admin = adminToken();
        String user = login("am-promote", USER_A_PHONE);
        long userId = userIdOf(user);

        // 先确认普通账号进不去
        assertThat(codeOf(expectAs(get("/api/admin/overview"), 403, null, user))).isEqualTo(3021);

        String promoted = callAuth(put("/api/admin/users/" + userId + "/roles"),
                admin, "{\"roleCodes\":[\"ROLE_ADMIN\"]}");
        assertThat(JsonPath.<List<String>>read(promoted, "$.data.roleCodes"))
                .containsExactly("ROLE_ADMIN");

        // 同一个 token 不需要重登：权限是按请求查库的，不是签在 token 里
        assertThat(codeOf(callAuth(get("/api/admin/overview"), user, null))).isEqualTo(0);

        // 降回普通用户
        callAuth(put("/api/admin/users/" + userId + "/roles"), admin,
                "{\"roleCodes\":[\"ROLE_NORMAL\"]}");
        assertThat(codeOf(expectAs(get("/api/admin/overview"), 403, null, user))).isEqualTo(3021);

        // 空集合：没有角色的账号还能登录却什么也做不了，比停用更隐蔽
        assertThat(codeOf(expectAs(put("/api/admin/users/" + userId + "/roles"),
                400, "{\"roleCodes\":[]}", admin))).isEqualTo(1040);
        assertThat(codeOf(expectAs(put("/api/admin/users/" + userId + "/roles"),
                400, "{\"roleCodes\":[\"ROLE_KING\"]}", admin))).isEqualTo(1040);
    }

    @Test
    @DisplayName("配置：白名单外的键与越界值一律 1039，合法值落库")
    void configWhitelistAndValidation() throws Exception {
        String admin = adminToken();

        String list = callAuth(get("/api/admin/config"), admin, null);
        List<Map<String, Object>> items = JsonPath.read(list, "$.data");
        assertThat(items).anyMatch(item -> "file_retention_days".equals(item.get("key")));
        assertThat(items).anyMatch(item -> "registration_invite_channels".equals(item.get("key")));
        // label/hint 由服务端给，前端不该自己维护一份中文说明
        assertThat(items).allMatch(item -> item.get("label") != null && item.get("hint") != null);

        // 合法值
        String written = callAuth(put("/api/admin/config"), admin,
                "{\"key\":\"file_retention_days\",\"value\":\"15\"}");
        assertThat(JsonPath.<String>read(written, "$.data.value")).isEqualTo("15");
        assertThat(jdbc.queryForObject(
                "SELECT config_value FROM system_config WHERE config_key = 'file_retention_days'",
                String.class)).isEqualTo("15");

        // 越界（下限 7：再小会让清理任务删掉刚上传的图）
        assertThat(codeOf(expectAs(put("/api/admin/config"), 400,
                "{\"key\":\"file_retention_days\",\"value\":\"3\"}", admin))).isEqualTo(1039);
        // 非整数
        assertThat(codeOf(expectAs(put("/api/admin/config"), 400,
                "{\"key\":\"file_retention_days\",\"value\":\"abc\"}", admin))).isEqualTo(1039);
        // 未知键：接口在，但这一项不允许在线改
        assertThat(codeOf(expectAs(put("/api/admin/config"), 400,
                "{\"key\":\"token_secret\",\"value\":\"hacked\"}", admin))).isEqualTo(1039);
        // 载体白名单
        assertThat(codeOf(expectAs(put("/api/admin/config"), 400,
                "{\"key\":\"registration_invite_channels\",\"value\":\"code,sms\"}", admin)))
                .isEqualTo(1039);

        // 被拒的请求不能改到库
        assertThat(jdbc.queryForObject(
                "SELECT config_value FROM system_config WHERE config_key = 'file_retention_days'",
                String.class)).isEqualTo("15");
    }

    @Test
    @DisplayName("每次变更都落一条审计：改状态与改配置都能查到")
    void auditTrail() throws Exception {
        String admin = adminToken();
        long adminId = userIdOf(admin);
        String target = login("am-audit", USER_B_PHONE);
        long targetId = userIdOf(target);

        String adminName = JsonPath.read(callAuth(get("/api/me"), admin, null), "$.data.username");

        callAuth(patch("/api/admin/users/" + targetId + "/status"), admin, "{\"status\":\"disabled\"}");
        callAuth(put("/api/admin/config"), admin,
                "{\"key\":\"file_retention_days\",\"value\":\"21\"}");

        String logs = callAuth(get("/api/admin/audit-logs"), admin, null);
        List<Map<String, Object>> rows = JsonPath.read(logs, "$.data.items");
        assertThat(rows).anyMatch(row -> "user.status.update".equals(row.get("action"))
                && ((Number) row.get("targetId")).longValue() == targetId
                && adminName.equals(row.get("operatorName")));
        assertThat(rows).anyMatch(row -> "config.write".equals(row.get("action"))
                && row.get("afterJson").toString().contains("file_retention_days"));
        // 前后值都要有：只记"改成了什么"回答不了"原来是什么"
        assertThat(rows).anyMatch(row -> "user.status.update".equals(row.get("action"))
                && row.get("beforeJson").toString().contains("active"));
        assertThat(adminId).isEqualTo(((Number) rows.get(0).get("operatorId")).longValue());
    }

    @Test
    @DisplayName("详情带所属家庭与角色全集；自己的行标 self")
    void detailShape() throws Exception {
        String admin = adminToken();
        String user = login("am-detail", USER_A_PHONE);
        long userId = userIdOf(user);
        long familyId = createFamily(user, "详情家庭");

        String detail = callAuth(get("/api/admin/users/" + userId), admin, null);
        assertThat(JsonPath.<Boolean>read(detail, "$.data.self")).isFalse();
        assertThat(JsonPath.<List<String>>read(detail, "$.data.roleCodes")).contains("ROLE_NORMAL");
        List<Map<String, Object>> families = JsonPath.read(detail, "$.data.families");
        // "创建了哪个家庭"看 isOwner；memberRole 现在只表示权限档位（创建者也是 parent）
        assertThat(families).anyMatch(f -> ((Number) f.get("familyId")).longValue() == familyId
                && Boolean.TRUE.equals(f.get("isOwner"))
                && "parent".equals(f.get("memberRole")));

        // 自己的行 self=true
        String mine = callAuth(get("/api/admin/users/" + userIdOf(admin)), admin, null);
        assertThat(JsonPath.<Boolean>read(mine, "$.data.self")).isTrue();

        // 不存在的用户 → 404/4010
        assertThat(codeOf(expectAs(get("/api/admin/users/99999999"), 404, null, admin)))
                .isEqualTo(4010);
    }

    @Test
    @DisplayName("家庭角色默认模板：整包读、逐格改、写审计、值没变不重复记、非法格 1020")
    void familyRoleDefaults() throws Exception {
        String admin = adminToken();

        // 1) 初始矩阵：3 个角色 + 全部格子（V13 的 21 格 + V17 疫苗权限）
        String before = callAuth(get("/api/admin/family-role-defaults"), admin, null);
        assertThat(JsonPath.<List<Map<String, Object>>>read(before, "$.data.roles")).hasSize(3);
        List<Map<String, Object>> rows = JsonPath.read(before, "$.data.permissions");
        assertThat(rows).hasSizeGreaterThanOrEqualTo(21);
        assertThat(allowOf(rows, "kid", "growth.edit")).isFalse();

        // 2) 逐格改：只动传上来的那一格，返回更新后的全集
        long auditBefore = countAudit("family_role_template");
        String updated = callAuth(put("/api/admin/family-role-defaults").contentType("application/json")
                .content("{\"permissions\":[{\"roleCode\":\"kid\",\"permCode\":\"growth.edit\",\"allow\":true}]}"),
                admin, null);
        assertThat(allowOf(JsonPath.read(updated, "$.data.permissions"), "kid", "growth.edit")).isTrue();
        assertThat(allowOf(JsonPath.read(updated, "$.data.permissions"), "parent", "child.edit")).isTrue();
        assertThat(jdbc.queryForObject("SELECT allow FROM family_role_template_permission "
                + "WHERE role_code = 'kid' AND perm_code = 'growth.edit'", Integer.class)).isEqualTo(1);
        assertThat(countAudit("family_role_template")).isEqualTo(auditBefore + 1);

        // 3) 幂等：同值再存一次，不写库也不多记一条审计
        callAuth(put("/api/admin/family-role-defaults").contentType("application/json")
                .content("{\"permissions\":[{\"roleCode\":\"kid\",\"permCode\":\"growth.edit\",\"allow\":true}]}"),
                admin, null);
        assertThat(countAudit("family_role_template")).isEqualTo(auditBefore + 1);

        // 4) 未知角色 / 未知权限项 / 空更新 → 400/1020，且不产生审计
        assertThat(codeOf(expectAs(put("/api/admin/family-role-defaults"), 400,
                "{\"permissions\":[{\"roleCode\":\"ghost\",\"permCode\":\"growth.edit\",\"allow\":true}]}",
                admin))).isEqualTo(1020);
        assertThat(codeOf(expectAs(put("/api/admin/family-role-defaults"), 400,
                "{\"permissions\":[{\"roleCode\":\"kid\",\"permCode\":\"ghost.perm\",\"allow\":true}]}",
                admin))).isEqualTo(1020);
        assertThat(codeOf(expectAs(put("/api/admin/family-role-defaults"), 400,
                "{\"permissions\":[]}", admin))).isEqualTo(1020);
        assertThat(countAudit("family_role_template")).isEqualTo(auditBefore + 1);
    }

    @Test
    @DisplayName("lastAdmin 与库里的活跃管理员数一致，避免前端把按钮画成点得动")
    void lastAdminFlagIsHonest() throws Exception {
        String admin = adminToken();
        long adminId = userIdOf(admin);
        long activeAdmins = jdbc.queryForObject(
                "SELECT COUNT(*) FROM sys_user_role ur JOIN sys_role r ON r.id = ur.role_id "
                        + "JOIN sys_user u ON u.id = ur.user_id "
                        + "WHERE ur.deleted_seq = 0 AND r.deleted_seq = 0 "
                        + "AND r.role_code = 'ROLE_ADMIN' AND u.status = 'active' AND u.deleted_seq = 0",
                Long.class);

        String mine = callAuth(get("/api/admin/users/" + adminId), admin, null);
        assertThat(JsonPath.<Boolean>read(mine, "$.data.lastAdmin"))
                .isEqualTo(activeAdmins == 1);
    }

    // ------------------------------------------------------------------ helpers

    private String adminToken() throws Exception {
        String token = login("am-admin", ADMIN_PHONE);
        grantAdmin(userIdOf(token));
        return token;
    }

    private void grantAdmin(long userId) {
        Long roleId = jdbc.queryForObject(
                "SELECT id FROM sys_role WHERE role_code = 'ROLE_ADMIN' AND deleted_seq = 0", Long.class);
        Integer has = jdbc.queryForObject("SELECT COUNT(*) FROM sys_user_role "
                + "WHERE user_id = ? AND role_id = ? AND deleted_seq = 0", Integer.class, userId, roleId);
        if (has != null && has > 0) {
            return;
        }
        jdbc.update("INSERT INTO sys_user_role(user_id, role_id, granted_at, deleted_seq) "
                + "VALUES (?, ?, ?, 0)", userId, roleId, System.currentTimeMillis());
    }

    /**
     * 断言失败响应。参数顺序是 {@code (期望状态, 请求体, token)}——读起来像"期望什么、发什么、谁发的"。
     *
     * <p>基座的 {@code callExpect} 是 {@code (状态, token, 请求体)}，两个相邻的字符串参数特别容易写反，
     * 而写反的症状是 {@code 401}（token 变成了请求体），看起来像登录态有问题。
     */
    private String expectAs(org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder builder,
                            int httpStatus, String body, String token) throws Exception {
        return callExpect(builder, httpStatus, token, body);
    }

    private static int codeOf(String body) {
        return JsonPath.<Number>read(body, "$.code").intValue();
    }

    private static Map<String, Object> firstItem(String body) {
        List<Map<String, Object>> items = JsonPath.read(body, "$.data.items");
        assertThat(items).as("列表不该为空").isNotEmpty();
        return items.get(0);
    }

    /** 取权限矩阵里某一格的 allow；找不到即失败（矩阵少了一格本身就是要拦的缺陷）。 */
    private static boolean allowOf(List<Map<String, Object>> rows, String roleCode, String permCode) {
        return rows.stream()
                .filter(row -> roleCode.equals(row.get("roleCode")) && permCode.equals(row.get("permCode")))
                .map(row -> Boolean.TRUE.equals(row.get("allow")))
                .findFirst()
                .orElseThrow(() -> new AssertionError(
                        "矩阵缺少 " + roleCode + " × " + permCode + " 这一格"));
    }

    private long countAudit(String targetType) {
        Long count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM sys_admin_log WHERE target_type = ?", Long.class, targetType);
        return count == null ? 0 : count;
    }
}
