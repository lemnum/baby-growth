package io.github.lemnum.growth.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 手机号作为<b>邀请的载体</b>：管理员按号发邀请，对方用这个号收短信进来。
 *
 * <p>这组用例守的规则：
 * <ol>
 *   <li><b>准入只由邀请控制</b>。没有有效邀请的手机号，连验证码都发不出去（{@code 403/3003}）——
 *       手机号不是"自助注册开关"，它和邀请码是同一件事的两种凭证</li>
 *   <li>邀请被这次注册<b>消费掉</b>（{@code used_count + 1}，{@code register_source=invite}）；
 *       多条邀请指向同一号码时只消耗最先到期的那条</li>
 *   <li>撤销之后号码就进不来了</li>
 *   <li>邀请码那条路不受影响（手机号是"多一种"，不是"换一种"）</li>
 *   <li>登录老账号时<b>默认</b>把当前微信绑上（换绑语义）：旧微信失去入口、旧 token 立刻失效；
 *       不勾选则完全不动绑定关系，也不踢人；勾了但微信已属别人 → 整次失败 5013</li>
 * </ol>
 */
class PhoneInviteE2ETest extends E2eSupport {

    @Test
    @DisplayName("手机号要被邀请才能注册：没邀请发码即 3003，发邀请后可建号并消费邀请")
    void phoneMustBeInvitedToRegister() throws Exception {
        String admin = adminToken();
        String phone = "13200000011";
        String ticket = ticketOf("pi-new-1");

        // 没有邀请：发码这一步就拦，短信都不该发出去
        String rejected = callExpect(post("/api/auth/sms/send"), 403, sendBody(phone, ticket));
        assertThat(JsonPath.<Number>read(rejected, "$.code").intValue()).isEqualTo(3003);

        // 管理员按号发邀请（真实接口，channel=phone）
        long inviteId = createPhoneInvite(admin, phone, 24, 1);

        call(post("/api/auth/sms/send"), sendBody(phone, ticket));
        String verified = call(post("/api/auth/sms/verify"), verifyBody(phone, ticket));
        String token = JsonPath.read(verified, "$.data.token");
        long userId = userIdOf(token);

        assertThat(activeIdentityCount(userId, "phone", phone)).isEqualTo(1);
        // 建号时就绑好了微信：下次打开直接静默登录，不用再收一次短信
        assertThat(activeIdentityCount(userId, "miniapp", "pi-new-1")).isEqualTo(1);
        assertThat(silentUserId("pi-new-1")).isEqualTo(userId);

        // 邀请被这次注册消费掉，来源记为 invite（不是 self——这条路的前提是被邀请）
        assertThat(usedCount(inviteId)).isEqualTo(1);
        assertThat(registerSource(userId)).isEqualTo("invite");
    }

    @Test
    @DisplayName("撤销的手机号邀请不能再用")
    void revokedPhoneInviteIsUseless() throws Exception {
        String admin = adminToken();
        String phone = "13200000012";
        long inviteId = createPhoneInvite(admin, phone, 24, 1);

        callAuth(delete("/api/admin/registration-invites/" + inviteId), admin, null);

        String rejected = callExpect(post("/api/auth/sms/send"), 403,
                sendBody(phone, ticketOf("pi-revoked")));
        assertThat(JsonPath.<Number>read(rejected, "$.code").intValue()).isEqualTo(3003);
    }

    @Test
    @DisplayName("多条邀请指向同一号码：只用掉最先到期的一条，另一条仍待用")
    void onlyOneInviteIsConsumed() throws Exception {
        String admin = adminToken();
        String phone = "13200000013";
        long soon = createPhoneInvite(admin, phone, 24, 1);
        long later = createPhoneInvite(admin, phone, 72, 1);

        String ticket = ticketOf("pi-two");
        call(post("/api/auth/sms/send"), sendBody(phone, ticket));
        call(post("/api/auth/sms/verify"), verifyBody(phone, ticket));

        // 24h 那条先用掉；72h 那条不该陪着一起消耗
        assertThat(usedCount(soon)).isEqualTo(1);
        assertThat(usedCount(later)).isZero();
    }

    @Test
    @DisplayName("邀请码注册仍然可用：手机号只是多了一种载体")
    void codeInviteStillWorks() throws Exception {
        String admin = adminToken();
        String code = createCodeInvite(admin, 24, 1);

        String ticket = ticketOf("pi-code");
        String registered = call(post("/api/auth/register/invite"),
                "{\"code\":\"" + code + "\",\"ticket\":\"" + ticket + "\"}");
        long userId = JsonPath.<Number>read(registered, "$.data.userId").longValue();

        assertThat(userId).isPositive();
        assertThat(silentUserId("pi-code")).isEqualTo(userId);
    }

    @Test
    @DisplayName("手机号登录默认绑定当前微信：旧微信失去入口，旧 token 立刻失效")
    void phoneLoginBindsCurrentWechatByDefault() throws Exception {
        long userId = createPhoneAccount("13200000021", "pi-bind-old");
        String oldToken = silentToken("pi-bind-old");

        // 另一台手机、另一个微信：用手机号登录老账号，不传 bindWechat（走默认）
        String second = loginByPhone("pi-bind-new", "13200000021", null);
        String fresh = JsonPath.read(second, "$.data.token");
        assertThat(userIdOf(fresh)).isEqualTo(userId);

        assertThat(activeIdentityCount(userId, "miniapp", "pi-bind-new")).isEqualTo(1);
        assertThat(activeIdentityCount(userId, "miniapp", "pi-bind-old")).isZero();
        assertThat(silentUserId("pi-bind-new")).isEqualTo(userId);
        assertThat(silentUserId("pi-bind-old")).isEqualTo(-1L);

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
        long userId = createPhoneAccount("13200000022", "pi-skip-old");
        String oldToken = silentToken("pi-skip-old");
        assertThat(userIdOf(oldToken)).isEqualTo(userId);
        int version = tokenVersionOf(userId);

        String plain = loginByPhone("pi-skip-new", "13200000022", false);
        String token = JsonPath.read(plain, "$.data.token");
        assertThat(userIdOf(token)).isEqualTo(userId);

        // 没有新增绑定、版本号没动、原微信仍是入口
        assertThat(activeIdentityCount(userId, "miniapp", "pi-skip-new")).isZero();
        assertThat(tokenVersionOf(userId)).isEqualTo(version);
        assertThat(silentUserId("pi-skip-old")).isEqualTo(userId);
        // 老设备也没被踢：取消勾选是一次纯登录，不是换绑
        assertThat(callAuth(get("/api/me"), oldToken, null)).contains("\"id\":" + userId);
    }

    @Test
    @DisplayName("勾了绑定但这个微信已绑别人账号：整次登录 5013，双方绑定都不动")
    void phoneLoginBindConflictFails() throws Exception {
        long userC = createPhoneAccount("13200000023", "pi-conf-c");
        long userD = createPhoneAccount("13200000024", "pi-conf-d");

        // 造一张"已属于 D 的微信"发起的会话票据：真实链路里这是"在别人的手机上退出后重新登录"。
        // 已绑定的微信走静默登录只会直接进 D，拿不到票据，所以这里只能直接写库
        String ticket = forgeTicket("pi-conf-d");

        String conflict = callExpect(post("/api/auth/sms/verify"), 409,
                "{\"phone\":\"13200000023\",\"code\":\"" + codeFor("13200000023", ticket)
                        + "\",\"ticket\":\"" + ticket + "\"}");
        assertThat(JsonPath.<Number>read(conflict, "$.code").intValue()).isEqualTo(5013);

        // 整次失败：C 的旧微信还在，D 的绑定也没被抢
        assertThat(activeIdentityCount(userC, "miniapp", "pi-conf-c")).isEqualTo(1);
        assertThat(activeIdentityCount(userD, "miniapp", "pi-conf-d")).isEqualTo(1);
        assertThat(activeIdentityCount(userC, "miniapp", "pi-conf-d")).isZero();
    }

    // ------------------------------------------------------------------ 辅助：管理员与邀请

    /**
     * 拿一个管理员 token：普通账号登录后补授 {@code ROLE_ADMIN}。
     *
     * <p>不走密码登录那套"造管理员"是因为手机号邀请接口要的是真实登录态。
     * 这个账号本身就是用手机号邀请进来的——顺带证明管理员也得先被邀请。
     */
    private String adminToken() throws Exception {
        String token = login("pi-admin", "13200000010");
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

    private long createPhoneInvite(String adminToken, String phone, int ttlHours, int maxUses)
            throws Exception {
        String body = "{\"channel\":\"phone\",\"targetValue\":\"" + phone + "\","
                + "\"ttlHours\":" + ttlHours + ",\"maxUses\":" + maxUses + "}";
        String resp = callAuth(post("/api/admin/registration-invites"), adminToken, body);
        return JsonPath.<Number>read(resp, "$.data.id").longValue();
    }

    private String createCodeInvite(String adminToken, int ttlHours, int maxUses) throws Exception {
        String body = "{\"channel\":\"code\",\"ttlHours\":" + ttlHours + ",\"maxUses\":" + maxUses + "}";
        String resp = callAuth(post("/api/admin/registration-invites"), adminToken, body);
        return JsonPath.read(resp, "$.data.code");
    }

    /** 静默登录拿票据。断言"这个微信还没有账号"是有意的：有账号就说明用例前提不成立。 */
    private String ticketOf(String openid) throws Exception {
        String silent = call(post("/api/auth/login/silent"), "{\"code\":\"mock:" + openid + "\"}");
        assertThat(JsonPath.<Object>read(silent, "$.data.token"))
                .as("openid=%s 在这个用例开始时不该已有账号", openid).isNull();
        return JsonPath.read(silent, "$.data.ticket");
    }

    private String sendBody(String phone, String ticket) throws Exception {
        return "{\"phone\":\"" + phone + "\",\"ticket\":\"" + ticket + "\","
                + "\"captchaToken\":\"" + captcha() + "\"}";
    }

    private String verifyBody(String phone, String ticket) {
        return "{\"phone\":\"" + phone + "\",\"code\":\"" + CapturingSmsConfig.code(phone)
                + "\",\"ticket\":\"" + ticket + "\"}";
    }

    private int usedCount(long inviteId) {
        return jdbc.queryForObject("SELECT used_count FROM registration_invite WHERE id = ?",
                Integer.class, inviteId);
    }

    private String registerSource(long userId) {
        return jdbc.queryForObject("SELECT register_source FROM sys_user WHERE id = ? AND deleted_seq = 0",
                String.class, userId);
    }

    // ------------------------------------------------------------------ 辅助：登录流程

    /** 静默登录拿票据 → 发码 → 校验，返回 verify 的完整响应。 */
    private String loginByPhone(String openid, String phone, Boolean bindWechat) throws Exception {
        String silent = call(post("/api/auth/login/silent"), "{\"code\":\"mock:" + openid + "\"}");
        Object token = JsonPath.read(silent, "$.data.token");
        if (token != null) {
            // 这个微信已经有账号：直接用它的 token，别再造一个（重复跑时会出现）
            return "{\"data\":{\"token\":\"" + token + "\"}}";
        }
        String ticket = JsonPath.read(silent, "$.data.ticket");
        call(post("/api/auth/sms/send"), sendBody(phone, ticket));
        Object bind = bindWechat == null ? "" : ",\"bindWechat\":" + bindWechat;
        return call(post("/api/auth/sms/verify"),
                "{\"phone\":\"" + phone + "\",\"code\":\"" + CapturingSmsConfig.code(phone)
                        + "\",\"ticket\":\"" + ticket + "\"" + bind + "}");
    }

    /** 发码后取验证码；用于先发码、再单独调 verify 的用例。 */
    private String codeFor(String phone, String ticket) throws Exception {
        call(post("/api/auth/sms/send"), sendBody(phone, ticket));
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
                        + "registered_at, activated_at, deleted_seq) VALUES (?, '', 'active', 'invite', ?, ?, 0)",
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
     * <p><b>不要用 {@link E2eSupport#login}</b>：这个 helper 会顺手发一条手机号邀请，
     * 而本类要验证的正是"有没有邀请"这件事——用了它就等于先把答案填上。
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
