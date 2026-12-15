package io.github.lemnum.growth.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import io.github.lemnum.growth.infrastructure.bootstrap.AdminBootstrapRunner;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * 用户名 + 密码登录、改密、绑定微信。
 *
 * <p>这组用例守的是三件容易做错的事：
 * <ol>
 *   <li><b>失败不泄漏信息</b>：用户名不存在和密码错必须长得一模一样（码、文案、耗时）</li>
 *   <li><b>改密要有旧密码</b>：否则拿到别人登录态的人可以直接改密，把主人锁在外面</li>
 *   <li><b>绑微信不能静默覆盖</b>：家庭里一台平板全家用，覆盖会让上一个人下次打开进了别人的账号</li>
 * </ol>
 */
class AccountPasswordE2ETest extends E2eSupport {

    @Autowired
    private AdminBootstrapRunner adminBootstrapRunner;

    // ------------------------------------------------------------------ 设密码与登录

    @Test
    @DisplayName("微信注册的账号设密码后，可以用用户名+密码登录，且还是同一个账号")
    void setPasswordThenLogin() throws Exception {
        String token = login("pw-wechat-1", "13410000001");
        long userId = userIdOf(token);

        String before = callAuth(get("/api/me"), token, null);
        assertThat(JsonPath.<Boolean>read(before, "$.data.hasPassword")).isFalse();
        assertThat(JsonPath.<Boolean>read(before, "$.data.wechatBound")).isTrue();
        String username = JsonPath.read(before, "$.data.username");

        String set = callAuth(put("/api/me/password"), token, "{\"newPassword\":\"Family2026\"}");
        assertThat(JsonPath.<Boolean>read(set, "$.data.hasPassword")).isTrue();

        String body = call(post("/api/auth/login/password"),
                "{\"username\":\"" + username + "\",\"password\":\"Family2026\"}");
        String newToken = JsonPath.read(body, "$.data.token");
        assertThat(newToken).isNotBlank();
        assertThat(userIdOf(newToken)).isEqualTo(userId);
    }

    @Test
    @DisplayName("密码错与用户名不存在返回同一个 1034，码和文案都一样")
    void wrongPasswordAndUnknownUserLookIdentical() throws Exception {
        createPasswordOnlyUser("pwexist", "Family2026");

        String wrong = callExpect(post("/api/auth/login/password"), 400,
                "{\"username\":\"pwexist\",\"password\":\"WrongPass1\"}");
        String missing = callExpect(post("/api/auth/login/password"), 400,
                "{\"username\":\"pwnobody\",\"password\":\"WrongPass1\"}");

        assertThat(JsonPath.<Number>read(wrong, "$.code").intValue()).isEqualTo(1034);
        assertThat(JsonPath.<Number>read(missing, "$.code").intValue()).isEqualTo(1034);
        assertThat(JsonPath.<String>read(wrong, "$.message"))
                .isEqualTo(JsonPath.<String>read(missing, "$.message"));
    }

    // ------------------------------------------------------------------ 改密

    @Test
    @DisplayName("改密码必须带对旧密码；改完之后旧密码立即失效")
    void changePasswordRequiresOldPassword() throws Exception {
        createPasswordOnlyUser("pwchange", "Family2026");
        String token = passwordLogin("pwchange", "Family2026");

        String noOld = callExpect(put("/api/me/password"), 400, token, "{\"newPassword\":\"Family2027\"}");
        assertThat(JsonPath.<Number>read(noOld, "$.code").intValue()).isEqualTo(1035);

        String wrongOld = callExpect(put("/api/me/password"), 400, token,
                "{\"oldPassword\":\"Nope12345\",\"newPassword\":\"Family2027\"}");
        assertThat(JsonPath.<Number>read(wrongOld, "$.code").intValue()).isEqualTo(1035);

        String ok = callAuth(put("/api/me/password"), token,
                "{\"oldPassword\":\"Family2026\",\"newPassword\":\"Family2027\"}");
        assertThat(JsonPath.<Boolean>read(ok, "$.data.hasPassword")).isTrue();

        String oldPassword = callExpect(post("/api/auth/login/password"), 400,
                "{\"username\":\"pwchange\",\"password\":\"Family2026\"}");
        assertThat(JsonPath.<Number>read(oldPassword, "$.code").intValue()).isEqualTo(1034);

        assertThat(passwordLogin("pwchange", "Family2027")).isNotBlank();
    }

    @Test
    @DisplayName("密码规则：太短、全数字、弱口令、等于用户名都拒")
    void weakPasswordRejected() throws Exception {
        createPasswordOnlyUser("pwweakuser", "Family2026");
        String token = passwordLogin("pwweakuser", "Family2026");

        for (String bad : new String[]{"short1", "1234567890", "password", "pwweakuser"}) {
            String resp = callExpect(put("/api/me/password"), 400, token,
                    "{\"oldPassword\":\"Family2026\",\"newPassword\":\"" + bad + "\"}");
            assertThat(JsonPath.<Number>read(resp, "$.code").intValue()).as(bad).isEqualTo(1036);
        }
    }

    // ------------------------------------------------------------------ 绑定微信

    // ------------------------------------------------------------------ 续期

    @Test
    @DisplayName("有效 token 能续期：换一张新的，到期时间重算，还是同一个账号")
    void refreshTokenRenewsSession() throws Exception {
        createPasswordOnlyUser("pwrefresh", "Family2026");
        String token = passwordLogin("pwrefresh", "Family2026");
        long userId = userIdOf(token);

        String body = callAuth(post("/api/auth/token/refresh"), token, null);
        String renewed = JsonPath.read(body, "$.data.token");
        assertThat(renewed).isNotBlank();
        // 必须换一张：续期若返回同一张，等于什么都没做（到期时间没推后）
        assertThat(renewed).isNotEqualTo(token);
        assertThat(JsonPath.<Number>read(body, "$.data.userId").longValue()).isEqualTo(userId);

        // 新 token 能用，且旧 token 仍然有效（续期不是"作废旧票"，那是换绑的语义）
        assertThat(JsonPath.<Number>read(callAuth(get("/api/me"), renewed, null), "$.data.id").longValue())
                .isEqualTo(userId);
        assertThat(JsonPath.<Number>read(callAuth(get("/api/me"), token, null), "$.data.id").longValue())
                .isEqualTo(userId);
    }

    @Test
    @DisplayName("没带 token 不能续期（否则谁都能凭 userId 白拿一张）")
    void refreshRequiresToken() throws Exception {
        String body = callExpect(post("/api/auth/token/refresh"), 401, null);
        assertThat(JsonPath.<Number>read(body, "$.code").intValue()).isEqualTo(2001);
    }

    @Test
    @DisplayName("换绑微信之后旧 token 续不了期（否则「换绑即踢人」白做）")
    void refreshRejectsStaleVersion() throws Exception {
        createPasswordOnlyUser("pwrefresh2", "Family2026");
        String token = passwordLogin("pwrefresh2", "Family2026");
        // 注意端点：bind-wechat 是首次绑定，**不**递增 token_version（账号本来就没有微信）；
        // 只有 wechat/rebind 才 +1。想要"旧 token 作废"必须先绑一次、再换绑。
        callAuth(post("/api/me/bind-wechat"), token,
                "{\"code\":\"mock:pwrf-old|pwrf-union-old\"}");
        String fresh = JsonPath.<String>read(
                callAuth(post("/api/me/wechat/rebind"), token,
                        "{\"code\":\"mock:pwrf-new|pwrf-union-new\"}"),
                "$.data.token");

        // 手上这张 token 的版本号已经落后，续期必须被拦（2003）
        String body = callExpect(post("/api/auth/token/refresh"), 401, token, null);
        assertThat(JsonPath.<Number>read(body, "$.code").intValue()).isEqualTo(2003);
        // 换绑时签发的新 token 则能正常续
        assertThat(JsonPath.<Number>read(
                callAuth(post("/api/auth/token/refresh"), fresh, null), "$.data.userId").longValue())
                .isGreaterThan(0);
    }

    @Test
    @DisplayName("停用的账号续不了期（状态在拦截器里就拦了，不会签出新票）")
    void refreshRejectsDisabled() throws Exception {
        createPasswordOnlyUser("pwrefresh3", "Family2026");
        String token = passwordLogin("pwrefresh3", "Family2026");
        jdbc.update("UPDATE sys_user SET status = 'disabled' WHERE username = 'pwrefresh3'");

        String body = callExpect(post("/api/auth/token/refresh"), 401, token, null);
        assertThat(JsonPath.<Number>read(body, "$.code").intValue()).isEqualTo(2001);
    }

    @Test
    @DisplayName("绑定微信后，这个微信静默登录直接进同一个账号（不用再输密码）")
    void bindWechatEnablesSilentLogin() throws Exception {
        createPasswordOnlyUser("pwbinder", "Family2026");
        String token = passwordLogin("pwbinder", "Family2026");
        long userId = userIdOf(token);

        String before = callAuth(get("/api/me"), token, null);
        assertThat(JsonPath.<Boolean>read(before, "$.data.wechatBound")).isFalse();

        String bound = callAuth(post("/api/me/bind-wechat"), token, "{\"code\":\"mock:pw-bind-1\"}");
        assertThat(JsonPath.<Boolean>read(bound, "$.data.wechatBound")).isTrue();

        // 注册开关是关的，但已经绑了微信 → 命中既有账号，不再要求邀请码
        String silent = call(post("/api/auth/login/silent"), "{\"code\":\"mock:pw-bind-1\"}");
        String silentToken = JsonPath.read(silent, "$.data.token");
        assertThat(silentToken).isNotBlank();
        assertThat(userIdOf(silentToken)).isEqualTo(userId);
    }

    @Test
    @DisplayName("同一个微信不能绑到两个账号；自己重复绑幂等成功")
    void bindWechatConflict() throws Exception {
        createPasswordOnlyUser("pwbindA", "Family2026");
        createPasswordOnlyUser("pwbindB", "Family2026");
        String tokenA = passwordLogin("pwbindA", "Family2026");
        String tokenB = passwordLogin("pwbindB", "Family2026");

        callAuth(post("/api/me/bind-wechat"), tokenA, "{\"code\":\"mock:pw-shared\"}");

        String conflict = callExpect(post("/api/me/bind-wechat"), 409, tokenB,
                "{\"code\":\"mock:pw-shared\"}");
        assertThat(JsonPath.<Number>read(conflict, "$.code").intValue()).isEqualTo(5013);

        String again = callAuth(post("/api/me/bind-wechat"), tokenA, "{\"code\":\"mock:pw-shared\"}");
        assertThat(JsonPath.<Boolean>read(again, "$.data.wechatBound")).isTrue();
    }

    // ------------------------------------------------------------------ 节流

    @Test
    @DisplayName("连续输错 5 次后，第 6 次直接 429，密码正确也进不去")
    void passwordLoginThrottled() throws Exception {
        createPasswordOnlyUser("pwthrottle", "Family2026");
        for (int i = 0; i < 5; i++) {
            callExpect(post("/api/auth/login/password"), 400,
                    "{\"username\":\"pwthrottle\",\"password\":\"WrongPass" + i + "\"}");
        }

        String limited = callExpect(post("/api/auth/login/password"), 429,
                "{\"username\":\"pwthrottle\",\"password\":\"Family2026\"}");
        assertThat(JsonPath.<Number>read(limited, "$.code").intValue()).isEqualTo(6004);
    }

    // ------------------------------------------------------------------ 管理员自举

    @Test
    @DisplayName("已有管理员时，自举器不会重复建号")
    void adminBootstrapIsIdempotent() {
        long before = countAdminUsers();
        assertThat(before).as("上下文启动时应当已经建出第一个管理员").isGreaterThan(0);

        adminBootstrapRunner.run(null);

        assertThat(countAdminUsers()).isEqualTo(before);
    }

    @Test
    @DisplayName("老管理员没有密码时，自举器补一个随机密码（否则重启后就登不进来了）")
    void adminWithoutPasswordGetsOne() {
        Long adminId = firstAdminId();
        jdbc.update("UPDATE sys_user_identity SET deleted_seq = id, deleted_at = ? "
                        + "WHERE user_id = ? AND provider = 'password' AND deleted_seq = 0",
                System.currentTimeMillis(), adminId);
        assertThat(passwordIdentityCount(adminId)).isZero();

        adminBootstrapRunner.run(null);

        assertThat(passwordIdentityCount(adminId)).isEqualTo(1);
    }

    // ------------------------------------------------------------------ 辅助

    private String passwordLogin(String username, String password) throws Exception {
        String body = call(post("/api/auth/login/password"),
                "{\"username\":\"" + username + "\",\"password\":\"" + password + "\"}");
        return JsonPath.read(body, "$.data.token");
    }

    private long countAdminUsers() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM sys_user u "
                + "JOIN sys_user_role ur ON ur.user_id = u.id "
                + "JOIN sys_role r ON r.id = ur.role_id "
                + "WHERE r.role_code = 'ROLE_ADMIN' "
                + "AND u.deleted_seq = 0 AND ur.deleted_seq = 0 AND r.deleted_seq = 0", Long.class);
    }

    private Long firstAdminId() {
        return jdbc.queryForObject("SELECT u.id FROM sys_user u "
                + "JOIN sys_user_role ur ON ur.user_id = u.id "
                + "JOIN sys_role r ON r.id = ur.role_id "
                + "WHERE r.role_code = 'ROLE_ADMIN' "
                + "AND u.deleted_seq = 0 AND ur.deleted_seq = 0 AND r.deleted_seq = 0 "
                + "ORDER BY u.id LIMIT 1", Long.class);
    }

    private int passwordIdentityCount(long userId) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM sys_user_identity "
                + "WHERE user_id = ? AND provider = 'password' AND deleted_seq = 0", Integer.class, userId);
    }
}
