package com.babygrowth.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 手机号准入：注册不需要邀请码，且登录时默认绑定当前微信。
 *
 * <p>这组用例守的是四条规则：
 * <ol>
 *   <li>手机号建号<b>不依赖邀请码</b>，但也不依赖"静默登录自动建号"那个开关——
 *       两者混成一个开关，就等于任何微信点开小程序自动有账号</li>
 *   <li>建号时把当前微信一起绑上，否则下次打开又要收一次短信</li>
 *   <li>老账号用手机号登录时，<b>默认</b>把当前微信绑上（换绑语义）：旧微信失去入口、
 *       旧 token 立刻失效。不勾选则完全不动绑定关系，也不踢人</li>
 *   <li>勾了绑定但这个微信已属别人 → 整次登录失败 5013，而不是静默跳过</li>
 * </ol>
 */
class PhoneRegisterE2ETest extends E2eSupport {

    @Test
    @DisplayName("手机号注册不需要邀请码，建号时把当前微信一起绑上")
    void phoneRegistrationNeedsNoInvite() throws Exception {
        // 静默登录这一支仍然只发票据：registration_open=false 是刻意保持的
        String silent = call(post("/api/auth/login/silent"), "{\"code\":\"mock:pr-new-1\"}");
        assertThat(JsonPath.<Object>read(silent, "$.data.token")).isNull();
        assertThat(JsonPath.<Boolean>read(silent, "$.data.needInvite")).isTrue();

        String verified = loginByPhone("pr-new-1", "13150000001", null);
        String token = JsonPath.read(verified, "$.data.token");
        long userId = userIdOf(token);

        assertThat(activeIdentityCount(userId, "phone", "13150000001")).isEqualTo(1);
        // 建号时就绑好了微信：下次打开直接静默登录，不用再收一次短信
        assertThat(activeIdentityCount(userId, "miniapp", "pr-new-1")).isEqualTo(1);
        assertThat(silentUserId("pr-new-1")).isEqualTo(userId);
    }

    @Test
    @DisplayName("关掉 phone_register_open：新号被拦 3003，老账号照常能收码")
    void phoneRegistrationCanBeSwitchedOff() throws Exception {
        createPhoneAccount("13150000002", "pr-off-1");
        jdbc.update("UPDATE system_config SET config_value = 'false' WHERE config_key = 'phone_register_open'");

        String silent = call(post("/api/auth/login/silent"), "{\"code\":\"mock:pr-off-2\"}");
        String ticket = JsonPath.read(silent, "$.data.ticket");

        // 新号：注册关着 → 发码这一步就拦掉，不用等到校验
        String rejected = callExpect(post("/api/auth/sms/send"), 403,
                "{\"phone\":\"13150000003\",\"ticket\":\"" + ticket + "\","
                        + "\"captchaToken\":\"" + captcha() + "\"}");
        assertThat(JsonPath.<Number>read(rejected, "$.code").intValue()).isEqualTo(3003);

        // 老账号：注册开关只拦"新建账号"，绝不拦已存在的人
        String allowed = call(post("/api/auth/sms/send"),
                "{\"phone\":\"13150000002\",\"ticket\":\"" + ticket + "\","
                        + "\"captchaToken\":\"" + captcha() + "\"}");
        assertThat(JsonPath.<Number>read(allowed, "$.data.retryAfterSeconds").intValue())
                .isGreaterThan(0);
    }

    @Test
    @DisplayName("手机号登录默认绑定当前微信：旧微信失去入口，旧 token 立刻失效")
    void phoneLoginBindsCurrentWechatByDefault() throws Exception {
        long userId = createPhoneAccount("13150000004", "pr-bind-old");
        String oldToken = silentToken("pr-bind-old");

        // 另一台手机、另一个微信：用手机号登录老账号，不传 bindWechat（走默认）
        String second = loginByPhone("pr-bind-new", "13150000004", null);
        String fresh = JsonPath.read(second, "$.data.token");
        assertThat(userIdOf(fresh)).isEqualTo(userId);

        assertThat(activeIdentityCount(userId, "miniapp", "pr-bind-new")).isEqualTo(1);
        assertThat(activeIdentityCount(userId, "miniapp", "pr-bind-old")).isZero();
        assertThat(silentUserId("pr-bind-new")).isEqualTo(userId);
        assertThat(silentUserId("pr-bind-old")).isEqualTo(-1L);

        // 换绑会 +1 版本号，旧微信手上那张 token 下一个请求就死
        String rejected = callExpect(get("/api/me"), 401, oldToken, null);
        assertThat(JsonPath.<Number>read(rejected, "$.code").intValue()).isEqualTo(2003);
        // 而这台刚登录的设备必须活着——签 token 时用的就是绑定后读回来的版本号
        assertThat(JsonPath.<Number>read(callAuth(get("/api/me"), fresh, null), "$.data.id").longValue())
                .isEqualTo(userId);
    }

    @Test
    @DisplayName("取消勾选：不动微信绑定，也不踢其他设备")
    void phoneLoginCanSkipBinding() throws Exception {
        long userId = createPhoneAccount("13150000005", "pr-skip-old");
        assertThat(activeIdentityCount(userId, "phone", "13150000005")).isEqualTo(1);
        String oldToken = silentToken("pr-skip-old");
        assertThat(userIdOf(oldToken)).isEqualTo(userId);
        int version = tokenVersionOf(userId);

        String plain = loginByPhone("pr-skip-new", "13150000005", false);
        String token = JsonPath.read(plain, "$.data.token");
        assertThat(userIdOf(token)).isEqualTo(userId);

        // 没有新增绑定、版本号没动、原微信仍是入口
        assertThat(activeIdentityCount(userId, "miniapp", "pr-skip-new")).isZero();
        assertThat(tokenVersionOf(userId)).isEqualTo(version);
        assertThat(silentUserId("pr-skip-old")).isEqualTo(userId);
        // 老设备也没被踢：取消勾选是一次纯登录，不是换绑
        assertThat(callAuth(get("/api/me"), oldToken, null)).contains("\"id\":" + userId);
    }

    @Test
    @DisplayName("勾了绑定但这个微信已绑别人账号：整次登录 5013，双方绑定都不动")
    void phoneLoginBindConflictFails() throws Exception {
        long userC = createPhoneAccount("13150000006", "pr-conf-c");
        long userD = createPhoneAccount("13150000007", "pr-conf-d");

        // 造一张"已属于 D 的微信"发起的会话票据：真实链路里这是"在别人的手机上退出后重新登录"。
        // 已绑定的微信走静默登录只会直接进 D，拿不到票据，所以这里只能直接写库
        String ticket = forgeTicket("pr-conf-d");

        String conflict = callExpect(post("/api/auth/sms/verify"), 409,
                "{\"phone\":\"13150000006\",\"code\":\"" + codeFor("13150000006", ticket)
                        + "\",\"ticket\":\"" + ticket + "\"}");
        assertThat(JsonPath.<Number>read(conflict, "$.code").intValue()).isEqualTo(5013);

        // 整次失败：C 的旧微信还在，D 的绑定也没被抢
        assertThat(activeIdentityCount(userC, "miniapp", "pr-conf-c")).isEqualTo(1);
        assertThat(activeIdentityCount(userD, "miniapp", "pr-conf-d")).isEqualTo(1);
        assertThat(activeIdentityCount(userC, "miniapp", "pr-conf-d")).isZero();
    }

    // ------------------------------------------------------------------ 辅助

    /** 静默登录拿票据 → 发码 → 校验，返回 verify 的完整响应。 */
    private String loginByPhone(String openid, String phone, Boolean bindWechat) throws Exception {
        String silent = call(post("/api/auth/login/silent"), "{\"code\":\"mock:" + openid + "\"}");
        Object token = JsonPath.read(silent, "$.data.token");
        if (token != null) {
            // 这个微信已经有账号：直接用它的 token，别再造一个（重复跑时会出现）
            return "{\"data\":{\"token\":\"" + token + "\"}}";
        }
        String ticket = JsonPath.read(silent, "$.data.ticket");
        call(post("/api/auth/sms/send"), "{\"phone\":\"" + phone + "\",\"ticket\":\"" + ticket
                + "\",\"captchaToken\":\"" + captcha() + "\"}");
        return call(post("/api/auth/sms/verify"),
                "{\"phone\":\"" + phone + "\",\"code\":\"" + CapturingSmsConfig.code(phone)
                        + "\",\"ticket\":\"" + ticket + "\""
                        + (bindWechat == null ? "" : ",\"bindWechat\":" + bindWechat) + "}");
    }

    /** 发码后取验证码；用于先发码、再单独调 verify 的用例。 */
    private String codeFor(String phone, String ticket) throws Exception {
        call(post("/api/auth/sms/send"), "{\"phone\":\"" + phone + "\",\"ticket\":\"" + ticket
                + "\",\"captchaToken\":\"" + captcha() + "\"}");
        return CapturingSmsConfig.code(phone);
    }

    /**
     * 造一个"手机号 + 某个微信"的既有账号，不走短信。
     *
     * <p>为了把"老账号用手机号登录"这条单独拎出来测，账号必须先存在——真建一次就要发一次码，
     * 紧接着再登录又要发一次，同号 60 秒内第二次会被 6001 挡住，测试会以频控的样子失败。
     */
    private long createPhoneAccount(String phone, String openid) {
        long now = System.currentTimeMillis();
        String username = "ph_" + phone;
        jdbc.update("INSERT INTO sys_user(username, nickname, status, register_source, "
                        + "registered_at, activated_at, deleted_seq) VALUES (?, '', 'active', 'self', ?, ?, 0)",
                username, now, now);
        long userId = jdbc.queryForObject(
                "SELECT id FROM sys_user WHERE username = ? AND deleted_seq = 0", Long.class, username);
        jdbc.update("INSERT INTO sys_user_identity(user_id, provider, identifier, "
                        + "allow_login, verified, verified_at, created_at, deleted_seq) "
                        + "VALUES (?, 'phone', ?, 1, 1, ?, ?, 0)", userId, phone, now, now);
        jdbc.update("INSERT INTO sys_user_identity(user_id, provider, identifier, "
                        + "allow_login, verified, verified_at, created_at, deleted_seq) "
                        + "VALUES (?, 'miniapp', ?, 1, 1, ?, ?, 0)",
                userId, appidPrefix() + "_" + openid, now, now);
        jdbc.update("INSERT INTO sys_user_role(user_id, role_id, granted_at, deleted_seq) "
                + "SELECT ?, id, ?, 0 FROM sys_role WHERE role_code = 'ROLE_NORMAL' AND deleted_seq = 0",
                userId, now);
        return userId;
    }

    /** 直接写一条 login_session，让某个已绑定的微信也能走到"手机号登录"那一支。 */
    private String forgeTicket(String openid) {
        String ticket = "tk-" + openid + "-" + System.nanoTime();
        long now = System.currentTimeMillis();
        jdbc.update("INSERT INTO login_session(ticket, appid, openid, stage, created_at, expire_at) "
                + "VALUES (?, ?, ?, 'created', ?, ?)",
                ticket, appidPrefix(), openid, now, now + 600_000L);
        return ticket;
    }

    /**
     * 小程序 appid 前缀，与 {@code AuthService} 里 {@code RuntimeEnv.orEnv(...)} 的取值顺序一致。
     *
     * <p>不能"从库里已有 miniapp 身份反推"：造第一个账号时库里还是空的，推不出来。
     */
    private String appidPrefix() {
        String fromEnv = System.getenv("WECHAT_APPID");
        if (fromEnv != null && !fromEnv.isBlank()) {
            return fromEnv;
        }
        return environment.getProperty("app.wechat.appid", "wx-local-dev");
    }

    /**
     * 直接静默登录拿 token。
     *
     * <p><b>不要用 {@link E2eSupport#login}</b>：那个 helper 会先把 {@code registration_open} 打开，
     * 之后任何"新微信静默登录"都会当场自动建号，拿到的就不是票据而是别人的 token——
     * 表现为断言里 expected 4 but was 5，看着像手机号没查着。
     */
    private String silentToken(String openid) throws Exception {
        String silent = call(post("/api/auth/login/silent"), "{\"code\":\"mock:" + openid + "\"}");
        return JsonPath.read(silent, "$.data.token");
    }

    /** 用某个微信静默登录，返回 userId；未登录（needInvite）返回 -1。 */
    private long silentUserId(String openid) throws Exception {
        String silent = call(post("/api/auth/login/silent"), "{\"code\":\"mock:" + openid + "\"}");
        Object token = JsonPath.read(silent, "$.data.token");
        if (token == null) {
            return -1L;
        }
        return userIdOf(String.valueOf(token));
    }

    private int tokenVersionOf(long userId) {
        return jdbc.queryForObject("SELECT token_version FROM sys_user WHERE id = ?", Integer.class, userId);
    }

    private int activeIdentityCount(long userId, String provider, String identifierFragment) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM sys_user_identity "
                        + "WHERE user_id = ? AND provider = ? AND identifier LIKE ? AND deleted_seq = 0",
                Integer.class, userId, provider, "%" + identifierFragment);
    }
}
