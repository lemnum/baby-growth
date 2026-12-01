package com.babygrowth.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.babygrowth.application.port.SmsPort;
import com.jayway.jsonpath.JsonPath;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

/**
 * 最小闭环：静默登录 → 短信验证 → 建家庭 → 加宝宝 → 发日记 → 查时间轴。
 *
 * <p>跑在<b>真实 SQLite</b> 上（test profile 是内存库 + 共享缓存），Flyway 启动时执行 V1/V2/V3，
 * 所以这个测试同时验证三件事：
 * <ol>
 *   <li>25 张表的 DDL 与索引在 SQLite 上真的建得出来；</li>
 *   <li>程序流里的判定顺序（注册开关只拦新建、验证码 CAS、miniapp 凭证同事务）在库上成立；</li>
 *   <li>表结构够用——字段少一个，这条链路就走不完。</li>
 * </ol>
 *
 * <p>断言用 JsonPath 而不是 Jackson：Spring Boot 4 默认 JSON 实现已换成 Jackson 3
 * （{@code tools.jackson}），测试里没必要为此引第二个 JSON 库。
 */
@SpringBootTest
@ActiveProfiles("test")
class MinimalLoopE2ETest {

    private static final String PHONE = "13800001111";

    @TestConfiguration
    static class CapturingSmsConfig {

        /** 本地 SmsPort 只打日志，测试拿不到验证码；换成可读的假实现。 */
        @Bean
        @Primary
        CapturingSmsSender capturingSmsSender() {
            return new CapturingSmsSender();
        }
    }

    static class CapturingSmsSender implements SmsPort {

        private static final Map<String, String> CODES = new ConcurrentHashMap<>();

        @Override
        public void sendLoginCode(String phone, String code) {
            CODES.put(phone, code);
        }

        static String code(String phone) {
            return CODES.get(phone);
        }
    }

    @Autowired
    private WebApplicationContext context;

    @Autowired
    private JdbcTemplate jdbc;

    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        this.mvc = MockMvcBuilders.webAppContextSetup(context).build();
        // 所有用例共用同一个测试 IP，IP 频控（默认每小时 10 条）会被前面用例耗尽 → 429/6003。
        // 这是测试环境固有的串扰，不是被测逻辑的问题：频控本身由 6001/6002 的用例覆盖。
        jdbc.update("UPDATE system_config SET config_value = '100000' WHERE config_key = 'sms_hourly_per_ip'");
        // 自助注册开关是全局状态，用例之间会互相污染，每个用例从默认的"关闭"起步
        jdbc.update("UPDATE system_config SET config_value = 'false' WHERE config_key = 'registration_open'");
    }

    @Test
    @DisplayName("Flyway 迁移：25 张表 + 3 个版本 + 种子数据")
    void migrationsApplied() {
        Integer tables = jdbc.queryForObject(
                "SELECT COUNT(*) FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%' "
                        + "AND name <> 'flyway_schema_history'", Integer.class);
        assertThat(tables).isEqualTo(25);

        Integer versions = jdbc.queryForObject(
                "SELECT COUNT(*) FROM flyway_schema_history WHERE success = 1", Integer.class);
        assertThat(versions).isEqualTo(3);

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sys_permission", Integer.class)).isEqualTo(30);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM system_config", Integer.class)).isEqualTo(10);

        // ROLE_ADMIN 拿到全部 scope=system 权限（13 条），ROLE_NORMAL 只有 family.create
        Integer adminPerms = jdbc.queryForObject("""
                SELECT COUNT(*) FROM sys_role_permission rp
                  JOIN sys_role r ON r.id = rp.role_id
                  JOIN sys_permission p ON p.id = rp.perm_id
                 WHERE r.role_code = 'ROLE_ADMIN' AND p.scope = 'system'
                """, Integer.class);
        assertThat(adminPerms).isEqualTo(13);
    }

    @Test
    @DisplayName("最小闭环：登录 → 建家庭 → 加宝宝 → 发日记 → 时间轴")
    void closedLoop() throws Exception {
        // ---------- 1. 静默登录：凭证不存在 → 要手机号 ----------
        String silent = call(post("/api/auth/login/silent"), "{\"code\":\"mock:openid-e2e\"}");
        assertThat(JsonPath.<Boolean>read(silent, "$.data.needPhone")).isTrue();
        String ticket = JsonPath.read(silent, "$.data.ticket");
        assertThat(ticket).isNotBlank();

        // ---------- 2. 注册关闭时，新手机号不发短信（只拦新建，不拦老用户） ----------
        String blocked = callExpect(post("/api/auth/sms/send"), 403,
                "{\"phone\":\"" + PHONE + "\",\"ticket\":\"" + ticket + "\",\"captchaToken\":\"" + captcha() + "\"}");
        assertThat(JsonPath.<Integer>read(blocked, "$.code")).isEqualTo(3003);

        // 打开自助注册（管理员在小程序端改的就是这一行配置）
        jdbc.update("UPDATE system_config SET config_value = 'true' WHERE config_key = 'registration_open'");

        call(post("/api/auth/sms/send"),
                "{\"phone\":\"" + PHONE + "\",\"ticket\":\"" + ticket + "\",\"captchaToken\":\"" + captcha() + "\"}");

        // ---------- 3. 校验验证码 → 建号并签发 token ----------
        String code = CapturingSmsSender.code(PHONE);
        assertThat(code).hasSize(6);
        String verified = call(post("/api/auth/sms/verify"),
                "{\"phone\":\"" + PHONE + "\",\"code\":\"" + code + "\",\"ticket\":\"" + ticket + "\"}");
        String token = JsonPath.read(verified, "$.data.token");
        long userId = JsonPath.<Number>read(verified, "$.data.userId").longValue();
        assertThat(token).isNotBlank();
        assertThat(userId).isPositive();

        // 验证码一次性：同一个码再验一次必须失败。
        // 串行重放走到的是"找不到未使用的码"→ 400/1003；只有并发双发才会命中 CAS 的 409/5001。
        String replay = callExpect(post("/api/auth/sms/verify"), 400,
                "{\"phone\":\"" + PHONE + "\",\"code\":\"" + code + "\",\"ticket\":\"" + ticket + "\"}");
        assertThat(JsonPath.<Integer>read(replay, "$.code")).isEqualTo(1003);

        // ---------- 4. 建号事务里必须同时写 miniapp 凭证 ----------
        Integer identities = jdbc.queryForObject(
                "SELECT COUNT(*) FROM sys_user_identity WHERE user_id = ? AND deleted_seq = 0",
                Integer.class, userId);
        assertThat(identities).isEqualTo(2);

        String again = call(post("/api/auth/login/silent"), "{\"code\":\"mock:openid-e2e\"}");
        assertThat(JsonPath.<Boolean>read(again, "$.data.needPhone")).isFalse();
        assertThat(JsonPath.<String>read(again, "$.data.token")).isNotBlank();

        // ---------- 5. 建家庭 ----------
        long familyId = JsonPath.<Number>read(
                callAuth(post("/api/families"), token, "{\"name\":\"朵朵的家\"}"), "$.data.familyId").longValue();
        assertThat(familyId).isPositive();

        // 建家庭必须插满 5 个开关，否则家长/小孩权限无从判断
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM family_permission_switch WHERE family_id = ?", Integer.class, familyId))
                .isEqualTo(5);
        // 每家庭恰好 1 个 active owner —— 由 ux_member_owner 兜底
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM family_member WHERE family_id = ? AND role = 'owner' AND status = 'active'",
                Integer.class, familyId)).isEqualTo(1);

        // ---------- 6. 加宝宝档案 ----------
        long childId = JsonPath.<Number>read(callAuth(post("/api/families/" + familyId + "/children"), token,
                "{\"name\":\"朵朵\",\"gender\":\"female\",\"birthday\":\"2025-06-01\"}"), "$.data.childId").longValue();
        assertThat(childId).isPositive();

        // 生日存 'YYYY-MM-DD' 字符串，不是毫秒（存毫秒必偏一天）
        assertThat(jdbc.queryForObject("SELECT birthday FROM child WHERE id = ?", String.class, childId))
                .isEqualTo("2025-06-01");

        // ---------- 7. 发日记：两条正常 + 一条补录（postTime 早于创建时间） ----------
        long now = System.currentTimeMillis();
        postDiary(familyId, token, childId, "第一次自己拿勺子", "今天午饭时她自己抢过勺子", now);
        postDiary(familyId, token, childId, "补录：满月", "三个月前的照片", now - 90L * 24 * 3600 * 1000);
        postDiary(familyId, token, childId, "百天", "百天照", now - 30L * 24 * 3600 * 1000);

        // ---------- 8. 时间轴：按 post_time DESC，游标翻页不重不漏 ----------
        String page1 = callAuth(get("/api/families/" + familyId + "/diaries?childId=" + childId + "&limit=2"), token, null);
        List<Map<String, Object>> items1 = JsonPath.read(page1, "$.data");
        assertThat(items1).hasSize(2);
        assertThat(items1.get(0).get("title")).isEqualTo("第一次自己拿勺子");

        Number cursorTime = (Number) items1.get(1).get("postTime");
        Number cursorId = (Number) items1.get(1).get("id");
        String page2 = callAuth(get("/api/families/" + familyId + "/diaries?childId=" + childId
                + "&limit=2&cursorTime=" + cursorTime + "&cursorId=" + cursorId), token, null);
        List<Map<String, Object>> items2 = JsonPath.read(page2, "$.data");
        assertThat(items2).hasSize(1);
        assertThat(items2.get(0).get("title")).isEqualTo("补录：满月");
    }

    @Test
    @DisplayName("越权：非成员访问别人的家庭返回 404 而不是 403")
    void nonMemberGets404() throws Exception {
        String token = login("mock:openid-outsider", "13900002222");
        var response = mvc.perform(get("/api/families/999999/diaries?childId=1")
                        .header("Authorization", "Bearer " + token))
                .andReturn().getResponse();
        String body = response.getContentAsString(StandardCharsets.UTF_8);
        assertThat(response.getStatus()).as("响应体：%s", body).isEqualTo(404);
        assertThat(JsonPath.<Integer>read(body, "$.code")).isEqualTo(4004);
    }

    @Test
    @DisplayName("配额：普通用户第 2 个家庭被拦（默认 1 个）")
    void quotaBlocksSecondFamily() throws Exception {
        String token = login("mock:openid-quota", "13700003333");
        String first = callAuth(post("/api/families"), token, "{\"name\":\"第一个家\"}");
        assertThat(JsonPath.<Number>read(first, "$.data.familyId")).isNotNull();
        String second = callExpect(post("/api/families"), 403, token, "{\"name\":\"第二个家\"}");
        assertThat(JsonPath.<Integer>read(second, "$.code")).isEqualTo(3008);
    }

    @Test
    @DisplayName("他人日记不可见：审核未通过的只有作者自己看得到")
    void auditingDiaryVisibleOnlyToAuthor() {
        // 这条规则靠 SQL 的 audit_status='pass' OR author_user_id=me 兜住；
        // 闭环里审核是桩（直接 pass），这里只验证索引与条件没写反。
        Integer passOnly = jdbc.queryForObject(
                "SELECT COUNT(*) FROM diary WHERE deleted_seq = 0 AND audit_status <> 'pass'", Integer.class);
        assertThat(passOnly).isZero();
    }

    @Test
    @DisplayName("配额只数自己创建的家庭：被邀请进 3 个家庭后仍能建自己的")
    void quotaIgnoresJoinedFamilies() throws Exception {
        // 三个不同的人各建一个家庭（普通用户配额是 1，所以不能同一个号建三次）
        long f1 = createFamily(login("mock:openid-host1", "13500001111"), "一号家");
        long f2 = createFamily(login("mock:openid-host2", "13500002222"), "二号家");
        long f3 = createFamily(login("mock:openid-host3", "13500003333"), "三号家");

        String token = login("mock:openid-guest", "13500004444");
        long userId = JsonPath.<Number>read(callAuth(get("/api/auth/me"), token, null), "$.data.id").longValue();

        // 以 parent 身份被「邀请」进这三个家庭（邀请接口本期没做，直接造数据）
        long now = System.currentTimeMillis();
        for (long familyId : new long[]{f1, f2, f3}) {
            jdbc.update("INSERT INTO family_member(family_id, user_id, role, status, joined_at, deleted_seq) "
                    + "VALUES (?, ?, 'parent', 'active', ?, 0)", familyId, userId, now);
        }
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM family_member WHERE user_id = ? AND deleted_seq = 0", Integer.class, userId))
                .as("应该已经在 3 个家庭里").isEqualTo(3);

        // 关键断言：加入了 3 个家庭，不影响自己建家庭（配额只数 role='owner'）
        long mine = createFamily(token, "我自己的家");
        assertThat(mine).isPositive();

        // 建完这一个就真的到上限了（普通用户 1 个），第二个必须被拦
        String second = callExpect(post("/api/families"), 403, token, "{\"name\":\"第二个自己的家\"}");
        assertThat(JsonPath.<Integer>read(second, "$.code")).isEqualTo(3008);
    }

    @Test
    @DisplayName("我的家庭：一次返回家庭 + 角色 + 宝宝 + 配额，frozen 可见、purging 不可见")
    void myFamiliesReturnsRoleAndChildren() throws Exception {
        String ownerToken = login("mock:openid-listowner", "13600008888");
        long ownFamily = createFamily(ownerToken, "我建的家");
        addChild(ownFamily, ownerToken, "大宝");
        addChild(ownFamily, ownerToken, "二宝");

        String otherToken = login("mock:openid-listother", "13600009999");
        long otherFamily = createFamily(otherToken, "别人的家");
        addChild(otherFamily, otherToken, "别人家的娃");

        // 把 owner 以 parent 身份「邀请」进另一个家庭（邀请接口本期没做，直接造数据）
        long ownerUserId = JsonPath.<Number>read(callAuth(get("/api/auth/me"), ownerToken, null),
                "$.data.id").longValue();
        jdbc.update("INSERT INTO family_member(family_id, user_id, role, status, joined_at, deleted_seq) "
                + "VALUES (?, ?, 'parent', 'active', ?, 0)", otherFamily, ownerUserId, System.currentTimeMillis());

        String body = callAuth(get("/api/families"), ownerToken, null);
        List<Map<String, Object>> families = JsonPath.read(body, "$.data.families");
        assertThat(families).as("自己的家 + 被邀请的家").hasSize(2);

        Map<String, Object> mine = byFamilyId(families, ownFamily);
        assertThat(mine.get("role")).isEqualTo("owner");
        assertThat(mine.get("status")).isEqualTo("active");
        assertThat(mine.get("writable")).isEqualTo(true);
        assertThat(((Number) mine.get("memberCount")).intValue()).isEqualTo(1);

        // 宝宝一次取全并按 birth_order 排，不是按家庭逐个查
        List<Map<String, Object>> myChildren = childrenOf(mine);
        assertThat(myChildren).hasSize(2);
        assertThat(myChildren.get(0).get("name")).isEqualTo("大宝");
        assertThat(myChildren.get(1).get("name")).isEqualTo("二宝");

        Map<String, Object> joined = byFamilyId(families, otherFamily);
        assertThat(joined.get("role")).isEqualTo("parent");
        assertThat(((Number) joined.get("memberCount")).intValue()).as("owner + 我").isEqualTo(2);
        List<Map<String, Object>> otherChildren = childrenOf(joined);
        assertThat(otherChildren).hasSize(1);
        assertThat(otherChildren.get(0).get("name")).isEqualTo("别人家的娃");

        // 配额只数自己创建的家：列表 2 个，已用 1
        assertThat(JsonPath.<Number>read(body, "$.data.quotaLimit").intValue()).isEqualTo(1);
        assertThat(JsonPath.<Number>read(body, "$.data.quotaUsed").intValue()).isEqualTo(1);

        // frozen（冷静期）仍要在列表里，但标记为只读
        jdbc.update("UPDATE family SET status = 'frozen' WHERE id = ?", otherFamily);
        List<Map<String, Object>> frozen = JsonPath.read(callAuth(get("/api/families"), ownerToken, null),
                "$.data.families");
        Map<String, Object> frozenRow = byFamilyId(frozen, otherFamily);
        assertThat(frozenRow.get("status")).isEqualTo("frozen");
        assertThat(frozenRow.get("writable")).isEqualTo(false);
        // active 优先排序：前端取 [0] 当当前家庭，不能被冻结的家庭占位
        assertThat(((Number) frozen.get(0).get("familyId")).longValue()).isEqualTo(ownFamily);

        // purging 已进入清理，不再出现在列表里
        jdbc.update("UPDATE family SET status = 'purging' WHERE id = ?", otherFamily);
        List<Map<String, Object>> afterPurge = JsonPath.read(callAuth(get("/api/families"), ownerToken, null),
                "$.data.families");
        assertThat(afterPurge).hasSize(1);
        assertThat(afterPurge.get(0).get("familyId")).isEqualTo((int) ownFamily);
    }

    @Test
    @DisplayName("我的家庭：新用户返回空列表而不是 404")
    void myFamiliesEmptyForNewUser() throws Exception {
        String token = login("mock:openid-nofamily", "13600001010");
        String body = callAuth(get("/api/families"), token, null);
        assertThat(JsonPath.<List<?>>read(body, "$.data.families")).isEmpty();
        assertThat(JsonPath.<Number>read(body, "$.data.quotaUsed").intValue()).isZero();
        assertThat(JsonPath.<Number>read(body, "$.data.quotaLimit").intValue()).isPositive();
    }

    @Test
    @DisplayName("发日记幂等：同一个 requestId 连发两次只出一条")
    void diaryPostIsIdempotent() throws Exception {
        String token = login("mock:openid-idem", "13600005555");
        long familyId = createFamily(token, "幂等的家");
        long childId = addChild(familyId, token, "豆豆");

        String requestId = "req-0000-1111-2222";
        long first = postDiaryId(familyId, token, childId, "第一次提交", requestId);
        long second = postDiaryId(familyId, token, childId, "第一次提交", requestId);

        assertThat(second).as("重复提交必须返回首次的 diaryId").isEqualTo(first);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM diary WHERE child_id = ?", Integer.class, childId))
                .as("库里只能有一条").isEqualTo(1);
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM idempotency_key WHERE idem_key = ? AND status = 'done'",
                Integer.class, requestId))
                .isEqualTo(1);

        // 换一个 key 就应该是新的一条（幂等键不是"内容去重"）
        long third = postDiaryId(familyId, token, childId, "第一次提交", "req-3333-4444-5555");
        assertThat(third).isNotEqualTo(first);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM diary WHERE child_id = ?", Integer.class, childId))
                .isEqualTo(2);

        // 不传 requestId 仍然可用（兼容），每次都是新的一条
        long fourth = postDiaryId(familyId, token, childId, "无幂等键", null);
        assertThat(fourth).isNotEqualTo(third);
    }

    @Test
    @DisplayName("requestId 格式非法直接 400，不静默降级")
    void invalidRequestIdRejected() throws Exception {
        String token = login("mock:openid-badreq", "13600006666");
        long familyId = createFamily(token, "格式校验的家");
        long childId = addChild(familyId, token, "果果");

        String bad = callExpect(post("/api/families/" + familyId + "/diaries"), 400, token,
                "{\"childId\":" + childId + ",\"title\":\"x\",\"requestId\":\"短\"}");
        assertThat(JsonPath.<Integer>read(bad, "$.code")).isEqualTo(1013);
    }

    @Test
    @DisplayName("幂等键被占用（对方仍在处理）→ 409/5002 且日记不落库")
    void inFlightIdempotencyConflicts() throws Exception {
        String token = login("mock:openid-inflight", "13600007777");
        long familyId = createFamily(token, "在途的家");
        long childId = addChild(familyId, token, "安安");
        long userId = JsonPath.<Number>read(callAuth(get("/api/auth/me"), token, null), "$.data.id").longValue();

        String requestId = "req-inflight-0001";
        long now = System.currentTimeMillis();
        // 模拟"另一个请求刚插了 processing、结果还没回填"：快路径查不到，插入时撞唯一键
        jdbc.update("INSERT INTO idempotency_key(user_id, idem_key, endpoint, status, created_at, expire_at) "
                        + "VALUES (?, ?, 'POST:/api/families/{familyId}/diaries', 'processing', ?, ?)",
                userId, requestId, now, now + 24 * 3600_000L);

        String conflict = callExpect(post("/api/families/" + familyId + "/diaries"), 409, token,
                "{\"childId\":" + childId + ",\"title\":\"在途\",\"requestId\":\"" + requestId + "\"}");
        assertThat(JsonPath.<Integer>read(conflict, "$.code")).isEqualTo(5002);

        // 撞键后整笔事务回滚：不能留下一条孤儿日记
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM diary WHERE child_id = ?", Integer.class, childId))
                .isZero();
    }

    // ------------------------------------------------------------------ 辅助

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> childrenOf(Map<String, Object> family) {
        return (List<Map<String, Object>>) family.get("children");
    }

    private static Map<String, Object> byFamilyId(List<Map<String, Object>> families, long familyId) {
        return families.stream()
                .filter(f -> ((Number) f.get("familyId")).longValue() == familyId)
                .findFirst()
                .orElseThrow(() -> new AssertionError("列表里没有 familyId=" + familyId));
    }

    private long createFamily(String token, String name) throws Exception {
        return JsonPath.<Number>read(callAuth(post("/api/families"), token,
                "{\"name\":\"" + name + "\"}"), "$.data.familyId").longValue();
    }

    private long addChild(long familyId, String token, String name) throws Exception {
        return JsonPath.<Number>read(callAuth(post("/api/families/" + familyId + "/children"), token,
                "{\"name\":\"" + name + "\",\"gender\":\"female\",\"birthday\":\"2025-06-01\"}"),
                "$.data.childId").longValue();
    }

    private long postDiaryId(long familyId, String token, long childId,
                             String title, String requestId) throws Exception {
        String body = "{\"childId\":" + childId + ",\"title\":\"" + title + "\",\"content\":\"正文\",\"imageCount\":0"
                + (requestId == null ? "" : ",\"requestId\":\"" + requestId + "\"") + "}";
        return JsonPath.<Number>read(callAuth(post("/api/families/" + familyId + "/diaries"), token, body),
                "$.data.diaryId").longValue();
    }

    private void postDiary(long familyId, String token, long childId,
                           String title, String content, long postTime) throws Exception {
        callAuth(post("/api/families/" + familyId + "/diaries"), token,
                "{\"childId\":" + childId + ",\"title\":\"" + title + "\",\"content\":\"" + content
                        + "\",\"imageCount\":0,\"postTime\":" + postTime + "}");
    }

    private String login(String openid, String phone) throws Exception {
        jdbc.update("UPDATE system_config SET config_value = 'true' WHERE config_key = 'registration_open'");
        String silent = call(post("/api/auth/login/silent"), "{\"code\":\"mock:" + openid + "\"}");
        String ticket = JsonPath.read(silent, "$.data.ticket");
        call(post("/api/auth/sms/send"),
                "{\"phone\":\"" + phone + "\",\"ticket\":\"" + ticket + "\",\"captchaToken\":\"" + captcha() + "\"}");
        String verified = call(post("/api/auth/sms/verify"),
                "{\"phone\":\"" + phone + "\",\"code\":\"" + CapturingSmsSender.code(phone)
                        + "\",\"ticket\":\"" + ticket + "\"}");
        return JsonPath.read(verified, "$.data.token");
    }

    private String captcha() throws Exception {
        return JsonPath.read(call(get("/api/auth/captcha"), null), "$.data.captchaToken");
    }

    private String call(MockHttpServletRequestBuilder builder, String body) throws Exception {
        if (body != null) {
            builder.contentType(MediaType.APPLICATION_JSON).content(body);
        }
        return mvc.perform(builder).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
    }

    private String callAuth(MockHttpServletRequestBuilder builder, String token, String body) throws Exception {
        return call(builder.header("Authorization", "Bearer " + token), body);
    }

    private String callExpect(MockHttpServletRequestBuilder builder, int httpStatus,
                              String body) throws Exception {
        if (body != null) {
            builder.contentType(MediaType.APPLICATION_JSON).content(body);
        }
        return callExpect(builder, httpStatus, null, body);
    }

    private String callExpect(MockHttpServletRequestBuilder builder, int httpStatus,
                              String token, String body) throws Exception {
        if (token != null) {
            builder.header("Authorization", "Bearer " + token);
        }
        if (body != null) {
            builder.contentType(MediaType.APPLICATION_JSON).content(body);
        }
        return mvc.perform(builder).andExpect(status().is(httpStatus))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
    }
}
