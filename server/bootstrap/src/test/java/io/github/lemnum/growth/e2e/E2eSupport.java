package io.github.lemnum.growth.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.github.lemnum.growth.application.auth.PasswordLoginThrottle;
import io.github.lemnum.growth.application.port.PasswordHasher;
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
import org.springframework.test.web.servlet.MvcResult;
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

    /** 密码登录节流是进程内单例，跨用例累积；所有用例共用一个来源 IP，不清会把后面的用例全变 429。 */
    @Autowired
    protected PasswordLoginThrottle passwordLoginThrottle;

    @Autowired
    protected PasswordHasher passwordHasher;

    /** 读 {@code app.audit.mock-verdict}：只有"全部通过"的容器才值得等审核落地。 */
    @Autowired
    protected org.springframework.core.env.Environment environment;

    protected MockMvc mvc;

    @BeforeEach
    void resetSharedState() {
        this.mvc = MockMvcBuilders.webAppContextSetup(context).build();
        passwordLoginThrottle.reset();
        // 所有用例共用同一个测试 IP，IP 频控（默认每小时 10 条）会被前面用例耗尽 → 429/6003。
        // 这是测试环境固有的串扰，不是被测逻辑的问题：频控本身由 6001/6002 的用例覆盖。
        jdbc.update("UPDATE system_config SET config_value = '100000' WHERE config_key = 'sms_hourly_per_ip'");
        // 自助注册开关是全局状态，用例之间会互相污染，每个用例从默认的"关闭"起步。
        // 它管的是"静默登录时直接建号"，打开等于任何微信点开小程序就有账号——
        // 准入只由邀请控制，所以它必须是关的，只在明确测"应急开放"的用例里临时打开
        jdbc.update("UPDATE system_config SET config_value = 'false' WHERE config_key = 'registration_open'");
        // 邀请可用的载体是全局配置，某个用例把它改成只有 code 会污染后面的手机号用例
        jdbc.update("UPDATE system_config SET config_value = 'code,phone' "
                + "WHERE config_key = 'registration_invite_channels'");
        // 家庭名称敏感词表是全局配置，某个用例清空后不能污染后面的用例
        jdbc.update("UPDATE system_config SET config_value = '傻逼,煞笔,操你,妈的,去死,加微信,加v,代开发票,博彩,赌博,色情' "
                + "WHERE config_key = 'family_name_banned_words'");
        // 幂等表跨用例共享：同一个 requestId 只能被一个用例占用，用完就清掉
        jdbc.update("DELETE FROM idempotency_key");
    }

    // ------------------------------------------------------------------ 场景构造

    /**
     * 完整登录：静默 → 发码 → 校验，返回 token。
     *
     * <p><b>不会打开 {@code registration_open}</b>。准入只由邀请控制，这个 helper 走的是真实路径：
     * 先给这个号码发一条手机号邀请（{@link #grantPhoneInvite}），再让用户用短信进来。
     * 早先的版本为了省事把注册开关打开，那等于绕过了被测的准入规则——
     * 一旦邀请判定写错，全量用例反而全绿。
     *
     * <p><b>手机号必须按测试类独占号段</b>，否则会以两种方式炸，而且都像"偶发失败"：
     * <ul>
     *   <li>同号 60 秒内再发 → {@code 6001}（两个类碰巧挨着跑才出现，单独跑某个类永远复现不了）</li>
     *   <li>同号 24 小时超 5 次 → {@code 6002}（跑得越多越容易挂）</li>
     * </ul>
     * 当前分配（新增测试类请挑一个没被用的段；{@code TestPhoneAllocationTest} 会拦截显式号码冲突）：
     * <pre>
     * 1312000xxx  AccountDeactivationE2ETest（会注销账号，别复用这个段）
     * 1313000xxx  WechatRebindE2ETest
     * 1314000xxx  VaccinationE2ETest
     * 1315000xxx  GrowthRecordE2ETest（常量 PHONE_BASE + 序号）
     * 1315100xxx  DiaryLocationE2ETest
     * 1316000xxx  ModerationE2ETest
     * 1316100xxx  NotificationE2ETest
     * 1317000xxx  DiaryArchiveE2ETest（归档索引 / 筛选 / 搜索 / 那年今日）
     * 1317200xxx  DiaryInteractionE2ETest（点赞 / 评论 / 删除恢复）
     * 1318000xxx  AlbumTodayE2ETest（相册历史上的今天）
     * 1318200xxx  DiaryCommentAuditRejectE2ETest
     * 1319000xxx  ChildProfileE2ETest
     * 1319100xxx  FamilyProfileE2ETest
     * 1319200xxx  DiaryCardInteractionE2ETest（卡片点赞态 / 点赞人身份 / 我的称谓）
     * 1319300xxx  AuditQuotaE2ETest
     * 1319400xxx  DiaryMultiChildE2ETest（多宝宝日记关联 / 删宝宝改派主归属）
     * 1320000xxx  PhoneInviteE2ETest（手机号邀请 / 登录绑定）
     * 1321000xxx  WechatAuditWiringE2ETest
     * 1322000xxx  TencentAuditLiveE2ETest（真密钥冒烟，默认不跑）
     * 1332000xxx  FamilyDeletionE2ETest（常量 PHONE_BASE + 序号）
     * 1332100xxx  TencentAuditWiringE2ETest
     * 1333000xxx  AdminManagementE2ETest
     * 1334000xxx  FamilyCoverAuditPolicyE2ETest
     * 1335000xxx  DemoModeE2ETest（示例模式开关公开配置 / 管理端切换）
     * 1341000xxx  AccountPasswordE2ETest
     * 1342000xxx  MemberInviteE2ETest（常量 PHONE_BASE + 序号）
     * 1350000xxx  1360000xxx  1370000xxx  1380000xxx  1381000xxx  1390000xxx  MinimalLoopE2ETest
     * 1352000xxx  OrphanCleanupE2ETest
     * 1353000xxx  RecycleBinE2ETest
     * 1361000xxx  DiaryImageE2ETest
     * 1361002xxx  DiaryEditImageE2ETest
     * 1362000xxx  DiaryAlbumE2ETest
     * 1362100xxx  ImageVariantE2ETest
     * 1371000xxx  DiaryLifecycleE2ETest
     * 1391000xxx  DiaryAuditRejectE2ETest / DiaryAuditPendingE2ETest（同段内号码互不重复）
     * 1392000xxx  FamilyCoverAuditRejectE2ETest / FamilyCoverAuditPendingE2ETest（同段内号码互不重复）
     * 1395000xxx  FamilyQuotaE2ETest
     * </pre>
     *
     * <p>准入改成"只由邀请控制"之后，号码冲突的后果变严重了：以前会顺带把账号建出来，
     * 冲突只是"两个类共用了一个账号"；现在第二个类撞到的可能是一个已注销、已停用的账号，
     * 表现为 403/3005，看着和它要测的东西毫无关系。
     */
    protected String login(String openid, String phone) throws Exception {
        String silent = call(post("/api/auth/login/silent"), "{\"code\":\"mock:" + openid + "\"}");
        // 测试库是文件库（跨运行持久），同一个 openid 第二次跑会直接命中账号、拿不到 ticket。
        // 不处理这一支的话，下一步会拿字符串 "null" 去换验证码，被 requireTicket 挡成 401。
        String existing = JsonPath.read(silent, "$.data.token");
        if (existing != null) {
            // 测试库会被复用（同一个 JVM 里 db 文件名只生成一次），所以重跑时这个微信已经有账号。
            // 这条分支不经过发短信，也就不会绑手机号；而"按手机号邀请"的用例依赖那条凭证，
            // 不补的话它们会以 1020/4004 的样子失败，看着像邀请功能坏了。
            ensurePhoneBound(JsonPath.<Number>read(silent, "$.data.userId").longValue(), phone);
            return existing;
        }
        // 首跑：这个号要能收码，必须先有一条手机号邀请
        grantPhoneInvite(phone);
        String ticket = JsonPath.read(silent, "$.data.ticket");
        call(post("/api/auth/sms/send"),
                "{\"phone\":\"" + phone + "\",\"ticket\":\"" + ticket + "\",\"captchaToken\":\"" + captcha() + "\"}");
        String verified = call(post("/api/auth/sms/verify"),
                "{\"phone\":\"" + phone + "\",\"code\":\"" + CapturingSmsConfig.code(phone)
                        + "\",\"ticket\":\"" + ticket + "\"}");
        return JsonPath.read(verified, "$.data.token");
    }

    /**
     * 直接写一条手机号邀请（{@code max_uses=1}，24 小时）。
     *
     * <p>为什么不走 {@code POST /api/admin/registration-invites}：那要先造一个管理员账号，
     * 再为每个用例多跑一次 HTTP。底座只需要"这个人已被邀请"这个前提，
     * 而"管理员怎么发邀请、发完长什么样"由 {@code PhoneInviteE2ETest} 专门覆盖。
     */
    protected void grantPhoneInvite(String phone) {
        long now = System.currentTimeMillis();
        jdbc.update("INSERT INTO registration_invite(code, channel, target_value, max_uses, used_count, "
                        + "status, expire_at, created_by, created_at, deleted_seq) "
                        + "VALUES (?, 'phone', ?, 1, 0, 'pending', ?, 1, ?, 0)",
                "T" + java.util.UUID.randomUUID().toString().replace("-", "").substring(0, 12).toUpperCase(),
                phone, now + 86_400_000L, now);
    }

    /** 保证这个手机号挂在该账号下（重跑复用账号时用；已有绑定就什么都不做）。 */
    private void ensurePhoneBound(long userId, String phone) {
        Integer bound = jdbc.queryForObject("SELECT COUNT(*) FROM sys_user_identity "
                + "WHERE provider = 'phone' AND identifier = ? AND deleted_seq = 0", Integer.class, phone);
        if (bound != null && bound > 0) {
            return;
        }
        long now = System.currentTimeMillis();
        jdbc.update("INSERT INTO sys_user_identity(user_id, provider, identifier, "
                        + "allow_login, verified, verified_at, created_at, deleted_seq) "
                        + "VALUES (?, 'phone', ?, 1, 1, ?, ?, 0)",
                userId, phone, now, now);
    }

    protected long userIdOf(String token) throws Exception {        return JsonPath.<Number>read(callAuth(get("/api/auth/me"), token, null), "$.data.id").longValue();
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

    /**
     * 把某人以 relative（亲友）身份塞进家庭。理由同 {@link #joinAsParent}：邀请接口本期没做。
     *
     * <p>亲友是这次改造里最容易出事的一档：权限判定若写成二元折叠"不是 parent 就按 kid 算"，
     * 亲友会拿到 kid 的 {@code diary.post=true}，于是能发日记而不报错。这条通道用来守那个回归。
     */
    protected void joinAsRelative(long familyId, long userId) {
        jdbc.update("INSERT INTO family_member(family_id, user_id, role, status, joined_at, deleted_seq) "
                + "VALUES (?, ?, 'relative', 'active', ?, 0)", familyId, userId, System.currentTimeMillis());
    }
    protected long postDiaryId(long familyId, String token, long childId,
                               String title, String requestId) throws Exception {
        String body = "{\"childId\":" + childId + ",\"title\":\"" + title + "\",\"content\":\"正文\""
                + (requestId == null ? "" : ",\"requestId\":\"" + requestId + "\"") + "}";
        long diaryId = JsonPath.<Number>read(
                callAuth(post("/api/families/" + familyId + "/diaries"), token, body),
                "$.data.diaryId").longValue();
        // 审核是异步的：绝大多数用例假设"发完就是 pass"，这里等它落地，
        // 否则断言会在"有时 auditing、有时 pass"之间随机翻车——而失败原因看起来毫不相关
        awaitAuditLandedIfPassMode(diaryId);
        return diaryId;
    }

    /**
     * 在"全部通过"的容器里等这一条审完；其它裁决（reject / auditing）立即返回。
     *
     * <p>不等的话，测试写起来就得处处假设"可能还没结论"，可读性会塌掉一大截，
     * 而它们要验证的本来是业务规则，不是审核时序。
     */
    protected void awaitAuditLandedIfPassMode(long diaryId) throws InterruptedException {
        if (!"pass".equals(environment.getProperty("app.audit.mock-verdict", "pass"))) {
            return;
        }
        long deadline = System.currentTimeMillis() + 5000;
        while (System.currentTimeMillis() < deadline) {
            String status = jdbc.queryForObject(
                    "SELECT audit_status FROM diary WHERE id = ?", String.class, diaryId);
            if ("pass".equals(status) || "reject".equals(status)) {
                return;
            }
            Thread.sleep(20);
        }
    }

    protected void postDiary(long familyId, String token, long childId,
                             String title, String content, long postTime) throws Exception {
        callAuth(post("/api/families/" + familyId + "/diaries"), token,
                "{\"childId\":" + childId + ",\"title\":\"" + title + "\",\"content\":\"" + content
                        + "\",\"postTime\":" + postTime + "}");
    }

    /**
     * 造一个"只有密码、没有微信"的账号——模拟 Web 端注册的人或管理员。
     *
     * <p>不走登录接口是因为现在没有"密码注册"入口（注册要么靠微信，要么靠邀请码），
     * 而密码登录的测试需要一个"微信从没见过"的账号。
     *
     * @return 新账号的 userId
     */
    protected long createPasswordOnlyUser(String username, String rawPassword) {
        long now = System.currentTimeMillis();
        jdbc.update("INSERT INTO sys_user(username, nickname, status, register_source, "
                        + "registered_at, activated_at, deleted_seq) VALUES (?, '', 'active', 'admin', ?, ?, 0)",
                username, now, now);
        Long userId = jdbc.queryForObject(
                "SELECT id FROM sys_user WHERE username = ? AND deleted_seq = 0", Long.class, username);
        jdbc.update("INSERT INTO sys_user_identity(user_id, provider, identifier, credential, "
                        + "allow_login, verified, verified_at, created_at, deleted_seq) "
                        + "VALUES (?, 'password', ?, ?, 1, 1, ?, ?, 0)",
                userId, String.valueOf(userId), passwordHasher.hash(rawPassword), now, now);
        jdbc.update("INSERT INTO sys_user_role(user_id, role_id, granted_at, deleted_seq) "
                + "SELECT ?, id, ?, 0 FROM sys_role WHERE role_code = 'ROLE_NORMAL' AND deleted_seq = 0",
                userId, now);
        return userId;
    }

    // ------------------------------------------------------------------ HTTP

    protected String captcha() throws Exception {
        return JsonPath.read(call(get("/api/auth/captcha"), null), "$.data.captchaToken");
    }

    protected String call(MockHttpServletRequestBuilder builder, String body) throws Exception {
        if (body != null) {
            builder.contentType(MediaType.APPLICATION_JSON).content(body);
        }
        // 不用 andExpect(isOk())：那样 429 只报"状态码不对"，看不出是 6001/6002/6003 哪一条频控。
        // 全量跑时最容易撞的就是这几条，少了响应体就等于少了线索（本类注释里已记过三次这类挂）
        MvcResult result = mvc.perform(builder).andReturn();
        int status = result.getResponse().getStatus();
        String content = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(status).as("HTTP %s，响应体：%s", status, content).isEqualTo(200);
        return content;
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

    // ------------------------------------------------------------------ 异步审核

    /**
     * 等日记的审核状态变成期望值。
     *
     * <p>审核在后台线程里跑，接口返回时结论还没出来。**不能用固定 sleep**：
     * 机器慢的时候会假失败，机器快的时候又要白等。轮询到点为止，超时才算失败。
     */
    protected boolean awaitDiaryAudit(long diaryId, String expected, long timeoutMillis)
            throws InterruptedException {
        return awaitValue("SELECT audit_status FROM diary WHERE id = ?", diaryId,
                expected, timeoutMillis);
    }

    /** 等评论的审核状态。{@code normal} = 通过，{@code reject} = 驳回。 */
    protected boolean awaitCommentAudit(long commentId, String expected, long timeoutMillis)
            throws InterruptedException {
        return awaitValue("SELECT status FROM diary_comment WHERE id = ?", commentId,
                expected, timeoutMillis);
    }

    /**
     * 等日记的标题与正文<b>两个分段</b>都落到期望状态。
     *
     * <p><b>不能只等 {@code diary.audit_status}</b>：那个聚合值是从两个分段列现算的
     * （见 {@code DiaryMapper} 的 CASE WHEN）。标题先回填成 reject，聚合立刻变 reject，
     * 而正文那时还停在 auditing——只等聚合值就断言分段，会在机器慢、后台任务抢写锁时随机失败。
     */
    protected boolean awaitDiarySegments(long diaryId, String expected, long timeoutMillis)
            throws InterruptedException {
        String sql = "SELECT CASE WHEN title_audit_status = ? AND text_audit_status = ? "
                + "THEN 1 ELSE 0 END FROM diary WHERE id = ?";
        long deadline = System.currentTimeMillis() + timeoutMillis;
        while (System.currentTimeMillis() < deadline) {
            Integer ok = jdbc.queryForObject(sql, Integer.class, expected, expected, diaryId);
            if (ok != null && ok == 1) {
                return true;
            }
            Thread.sleep(30);
        }
        return false;
    }

    private boolean awaitValue(String sql, long id, String expected, long timeoutMillis)
            throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMillis;
        String last = null;
        while (System.currentTimeMillis() < deadline) {
            last = jdbc.queryForObject(sql, String.class, id);
            if (expected.equals(last)) {
                return true;
            }
            Thread.sleep(30);
        }
        throw new AssertionError("等审核结果超时：期望 " + expected + "，实际 " + last);
    }
}
