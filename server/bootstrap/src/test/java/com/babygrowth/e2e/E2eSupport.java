package com.babygrowth.e2e;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

/**
 * 端到端测试的公共底座：真实 SQLite + 完整 Spring 容器 + MockMvc。
 *
 * <p>抽出来是因为"造一个能发日记的场景"要五步（登录 → 建家庭 → 加宝宝 → 发日记），
 * 每个测试类抄一遍必然漂移。这里只放**场景构造**，断言留在各测试类。
 *
 * <p>为什么不用 H2/内存库：见 {@code application-test.yml}——内存库在最后一条连接关闭时销毁，
 * Flyway 迁完就没了。文件库才能验证真实 DDL。
 */
@SpringBootTest
@ActiveProfiles("test")
@Import(CapturingSmsConfig.class)
abstract class E2eSupport {

    @Autowired
    protected WebApplicationContext context;

    @Autowired
    protected JdbcTemplate jdbc;

    protected MockMvc mvc;

    @BeforeEach
    void resetSharedState() {
        this.mvc = MockMvcBuilders.webAppContextSetup(context).build();
        // 所有用例共用同一个测试 IP，IP 频控（默认每小时 10 条）会被前面用例耗尽 → 429/6003。
        // 这是测试环境固有的串扰，不是被测逻辑的问题：频控本身由 6001/6002 的用例覆盖。
        jdbc.update("UPDATE system_config SET config_value = '100000' WHERE config_key = 'sms_hourly_per_ip'");
        // 自助注册开关是全局状态，用例之间会互相污染，每个用例从默认的"关闭"起步
        jdbc.update("UPDATE system_config SET config_value = 'false' WHERE config_key = 'registration_open'");
        // 幂等表跨用例共享：同一个 requestId 只能被一个用例占用，用完就清掉
        jdbc.update("DELETE FROM idempotency_key");
    }

    // ------------------------------------------------------------------ 场景构造

    /**
     * 完整登录：静默 → 发码 → 校验，返回 token。会把注册开关打开（用完由 @BeforeEach 复位）。
     *
     * <p><b>手机号必须按测试类独占号段</b>，否则会以两种方式炸，而且都像"偶发失败"：
     * <ul>
     *   <li>同号 60 秒内再发 → {@code 6001}（两个类碰巧挨着跑才出现，单独跑某个类永远复现不了）</li>
     *   <li>同号 24 小时超 5 次 → {@code 6002}（跑得越多越容易挂）</li>
     * </ul>
     * 当前分配（新增测试类请挑一个没被用的段）：
     * <pre>
     * 1371000xxx  DiaryLifecycleE2ETest
     * 1361000xxx  DiaryImageE2ETest
     * 1391000xxx  DiaryAuditRejectE2ETest / DiaryAuditPendingE2ETest
     * 1381000xxx  MinimalLoopE2ETest
     * 1390000xxx / 1380000xxx / 1370000xxx / 1360000xxx  MinimalLoopE2ETest（其余账号）
     * 1352000xxx  OrphanCleanupE2ETest
     * 13420000xxx MemberInviteE2ETest（成员 / 邀请 / 开关）
     * 1332000xxx  TencentAuditWiringE2ETest（内容审核接腾讯云的装配验证）
     * 1322000xxx  TencentAuditLiveE2ETest（真密钥冒烟，默认不跑）
     * 1321000xxx  WechatAuditWiringE2ETest（微信审核装配）
     * </pre>
     */
    protected String login(String openid, String phone) throws Exception {
        jdbc.update("UPDATE system_config SET config_value = 'true' WHERE config_key = 'registration_open'");
        String silent = call(post("/api/auth/login/silent"), "{\"code\":\"mock:" + openid + "\"}");
        String ticket = JsonPath.read(silent, "$.data.ticket");
        call(post("/api/auth/sms/send"),
                "{\"phone\":\"" + phone + "\",\"ticket\":\"" + ticket + "\",\"captchaToken\":\"" + captcha() + "\"}");
        String verified = call(post("/api/auth/sms/verify"),
                "{\"phone\":\"" + phone + "\",\"code\":\"" + CapturingSmsConfig.code(phone)
                        + "\",\"ticket\":\"" + ticket + "\"}");
        return JsonPath.read(verified, "$.data.token");
    }

    protected long userIdOf(String token) throws Exception {
        return JsonPath.<Number>read(callAuth(get("/api/auth/me"), token, null), "$.data.id").longValue();
    }

    protected long createFamily(String token, String name) throws Exception {
        return JsonPath.<Number>read(callAuth(post("/api/families"), token,
                "{\"name\":\"" + name + "\"}"), "$.data.familyId").longValue();
    }

    protected long addChild(long familyId, String token, String name) throws Exception {
        return JsonPath.<Number>read(callAuth(post("/api/families/" + familyId + "/children"), token,
                "{\"name\":\"" + name + "\",\"gender\":\"female\",\"birthday\":\"2025-06-01\"}"),
                "$.data.childId").longValue();
    }

    /**
     * 把某人以 parent 身份塞进家庭。邀请接口本期没做，只能直接造数据；
     * 造完记得 group 的开关是建家庭时插的默认值（家长默认有删自己日记的权限）。
     */
    protected void joinAsParent(long familyId, long userId) {
        jdbc.update("INSERT INTO family_member(family_id, user_id, role, status, joined_at, deleted_seq) "
                + "VALUES (?, ?, 'parent', 'active', ?, 0)", familyId, userId, System.currentTimeMillis());
    }

    protected long postDiaryId(long familyId, String token, long childId,
                               String title, String requestId) throws Exception {
        String body = "{\"childId\":" + childId + ",\"title\":\"" + title + "\",\"content\":\"正文\""
                + (requestId == null ? "" : ",\"requestId\":\"" + requestId + "\"") + "}";
        return JsonPath.<Number>read(callAuth(post("/api/families/" + familyId + "/diaries"), token, body),
                "$.data.diaryId").longValue();
    }

    protected void postDiary(long familyId, String token, long childId,
                             String title, String content, long postTime) throws Exception {
        callAuth(post("/api/families/" + familyId + "/diaries"), token,
                "{\"childId\":" + childId + ",\"title\":\"" + title + "\",\"content\":\"" + content
                        + "\",\"postTime\":" + postTime + "}");
    }

    // ------------------------------------------------------------------ HTTP

    protected String captcha() throws Exception {
        return JsonPath.read(call(get("/api/auth/captcha"), null), "$.data.captchaToken");
    }

    protected String call(MockHttpServletRequestBuilder builder, String body) throws Exception {
        if (body != null) {
            builder.contentType(MediaType.APPLICATION_JSON).content(body);
        }
        return mvc.perform(builder).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
    }

    protected String callAuth(MockHttpServletRequestBuilder builder, String token, String body) throws Exception {
        return call(builder.header("Authorization", "Bearer " + token), body);
    }

    protected String callExpect(MockHttpServletRequestBuilder builder, int httpStatus,
                                String body) throws Exception {
        return callExpect(builder, httpStatus, null, body);
    }

    protected String callExpect(MockHttpServletRequestBuilder builder, int httpStatus,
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

    // ------------------------------------------------------------------ 结构化读取

    @SuppressWarnings("unchecked")
    protected static List<Map<String, Object>> childrenOf(Map<String, Object> family) {
        return (List<Map<String, Object>>) family.get("children");
    }

    protected static Map<String, Object> byFamilyId(List<Map<String, Object>> families, long familyId) {
        return families.stream()
                .filter(f -> ((Number) f.get("familyId")).longValue() == familyId)
                .findFirst()
                .orElseThrow(() -> new AssertionError("列表里没有 familyId=" + familyId));
    }
}
