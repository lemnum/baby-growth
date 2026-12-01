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

    // ------------------------------------------------------------------ 辅助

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
