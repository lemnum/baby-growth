package io.github.lemnum.growth.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 换绑微信（{@code POST /api/me/wechat/rebind}）与"登录时顺带绑定"（{@code /api/auth/login/password} 的
 * {@code bindWechatCode}）。
 *
 * <p>换绑是**替换**而不是追加，所以这组用例守的是六条一旦写错就会让人"进不来"或"进得去"的规则：
 * <ol>
 *   <li>旧微信必须真的失去入口（只查最新一条凭证、漏退役 union 行，都会让旧微信还能登回来）</li>
 *   <li>没有密码的账号不许换绑（换完旧微信掉出 + 没密码 = 永久锁死，且没有找回通道）</li>
 *   <li>不能把别人已绑的微信抢过来，且抢失败时不能破坏原有绑定</li>
 *   <li>换绑之后<b>旧会话要立刻死</b>，不能等到 token 过期（7 天）——否则等于锁换了、旧钥匙还能开</li>
 *   <li>换绑之后<b>当前这台设备要继续活着</b>（它用的也是旧版本 token，必须换一张新的）</li>
 *   <li>{@code /api/me} 的 {@code isAdmin} 要跟着角色走（前端靠它决定画不画管理员专区）</li>
 * </ol>
 */
class WechatRebindE2ETest extends E2eSupport {

    @Test
    @DisplayName("换绑后：新微信静默登录进同一个账号，旧微信回到邀请码页")
    void rebindMovesLoginToNewWechat() throws Exception {
        createPasswordOnlyUser("pwrebind1", "Family2026");
        String token = passwordLogin("pwrebind1", "Family2026");
        long userId = userIdOf(token);

        callAuth(post("/api/me/bind-wechat"), token, "{\"code\":\"mock:rb-old-1|rb-union-old-1\"}");
        assertThat(silentUserId("rb-old-1")).isEqualTo(userId);

        String rebound = callAuth(post("/api/me/wechat/rebind"), token,
                "{\"code\":\"mock:rb-new-1|rb-union-new-1\"}");
        assertThat(JsonPath.<Boolean>read(rebound, "$.data.me.wechatBound")).isTrue();

        // 新微信：命中 miniapp 凭证，免密进同一个账号
        assertThat(silentUserId("rb-new-1")).isEqualTo(userId);
        // 旧微信：miniapp 与 union 都被退役，回到"需要邀请码"
        String oldSilent = call(post("/api/auth/login/silent"), "{\"code\":\"mock:rb-old-1|rb-union-old-1\"}");
        assertThat(JsonPath.<Object>read(oldSilent, "$.data.token")).isNull();
        assertThat(JsonPath.<Boolean>read(oldSilent, "$.data.needInvite")).isTrue();

        // 落库核对：旧的软删、新的有效，且 union 已换成新的
        assertThat(activeIdentityCount(userId, "miniapp", "rb-new-1")).isEqualTo(1);
        assertThat(activeIdentityCount(userId, "miniapp", "rb-old-1")).isZero();
        assertThat(activeIdentityCount(userId, "wechat_union", "rb-union-new-1")).isEqualTo(1);
        assertThat(activeIdentityCount(userId, "wechat_union", "rb-union-old-1")).isZero();
    }

    @Test
    @DisplayName("换绑后旧 token 立刻失效（2003），当前设备拿到的新 token 继续可用")
    void rebindKicksOldSessionImmediately() throws Exception {
        createPasswordOnlyUser("pwrebindkick", "Family2026");
        String token = passwordLogin("pwrebindkick", "Family2026");
        long userId = userIdOf(token);

        callAuth(post("/api/me/bind-wechat"), token, "{\"code\":\"mock:rb-kick-old\"}");
        assertThat(callAuth(get("/api/me"), token, null)).contains("\"id\":" + userId);

        String rebound = callAuth(post("/api/me/wechat/rebind"), token,
                "{\"code\":\"mock:rb-kick-new\"}");
        String fresh = JsonPath.read(rebound, "$.data.token");
        assertThat(fresh).isNotBlank();

        // 换绑前那张 token：下一个请求就被拦。token 本身在有效期内，靠 token_version 才拦得住，
        // 所以这条断言实际上是在验"版本号进了 payload、也进了库"
        String rejected = callExpect(get("/api/me"), 401, token, null);
        assertThat(JsonPath.<Number>read(rejected, "$.code").intValue()).isEqualTo(2003);

        // 回执里的新 token 必须能用——不回它的话，换绑成功的那一刻用户自己先掉线
        assertThat(JsonPath.<Number>read(callAuth(get("/api/me"), fresh, null), "$.data.id").longValue())
                .isEqualTo(userId);
    }

    @Test
    @DisplayName("没有密码的账号不许换绑（1038），否则换完就永久进不来")
    void rebindRequiresPassword() throws Exception {
        // 号段 1312000xxx 归 AccountDeactivationE2ETest：那个类会把账号注销，
        // 同号在本类登录会拿到 403/3005（"账号已注销"），看起来像换绑逻辑坏了
        String token = login("rb-nopw-1", "13130000001");
        long userId = userIdOf(token);
        assertThat(JsonPath.<Boolean>read(callAuth(get("/api/me"), token, null),
                "$.data.hasPassword")).isFalse();

        String rejected = callExpect(post("/api/me/wechat/rebind"), 400, token,
                "{\"code\":\"mock:rb-nopw-target\"}");
        assertThat(JsonPath.<Number>read(rejected, "$.code").intValue()).isEqualTo(1038);

        // 原绑定（这个微信）不能被破坏
        assertThat(silentUserId("rb-nopw-1")).isEqualTo(userId);
    }

    @Test
    @DisplayName("抢别人已绑的微信报 5013，且原账号的绑定不受影响")
    void rebindCannotStealAnotherBinding() throws Exception {
        createPasswordOnlyUser("pwrebindA", "Family2026");
        createPasswordOnlyUser("pwrebindB", "Family2026");
        String tokenA = passwordLogin("pwrebindA", "Family2026");
        String tokenB = passwordLogin("pwrebindB", "Family2026");
        long userA = userIdOf(tokenA);

        callAuth(post("/api/me/bind-wechat"), tokenA, "{\"code\":\"mock:rb-shared-1\"}");

        String conflict = callExpect(post("/api/me/wechat/rebind"), 409, tokenB,
                "{\"code\":\"mock:rb-shared-1\"}");
        assertThat(JsonPath.<Number>read(conflict, "$.code").intValue()).isEqualTo(5013);
        // 顺序错了的话这里会变成 0：先把 B 的凭证删了再报冲突，B 就锁死了
        assertThat(silentUserId("rb-shared-1")).isEqualTo(userA);
        // 抢失败也不能把 B 的会话踢掉——什么都没变，凭什么踢
        assertThat(JsonPath.<Number>read(callAuth(get("/api/me"), tokenB, null), "$.data.id").longValue())
                .isNotEqualTo(userA);
    }

    @Test
    @DisplayName("重复换绑到同一个微信是幂等的，不会把自己弄丢")
    void rebindIsIdempotent() throws Exception {
        createPasswordOnlyUser("pwrebind2", "Family2026");
        String token = passwordLogin("pwrebind2", "Family2026");
        long userId = userIdOf(token);

        String first = callAuth(post("/api/me/wechat/rebind"), token,
                "{\"code\":\"mock:rb-same|rb-same-union\"}");
        assertThat(JsonPath.<Boolean>read(first, "$.data.me.wechatBound")).isTrue();
        long versionAfterFirst = tokenVersionOf(userId);

        // 第二次必须用回执里的 token：第一次换绑已经把那之前的 token 全作废了
        String fresh = JsonPath.read(first, "$.data.token");
        String again = callAuth(post("/api/me/wechat/rebind"), fresh,
                "{\"code\":\"mock:rb-same|rb-same-union\"}");

        assertThat(JsonPath.<Boolean>read(again, "$.data.me.wechatBound")).isTrue();
        assertThat(silentUserId("rb-same")).isEqualTo(userId);
        assertThat(activeIdentityCount(userId, "miniapp", "rb-same")).isEqualTo(1);
        // 幂等分支不该再 +1：什么都没变，凭什么把别人的会话踢掉
        assertThat(tokenVersionOf(userId)).isEqualTo(versionAfterFirst);
    }

    @Test
    @DisplayName("密码登录不传 bindWechatCode：不动微信绑定，也不踢任何会话")
    void passwordLoginWithoutBindKeepsWechatUntouched() throws Exception {
        createPasswordOnlyUser("pwloginplain", "Family2026");
        String token = passwordLogin("pwloginplain", "Family2026");
        long userId = userIdOf(token);
        int version = tokenVersionOf(userId);

        assertThat(activeIdentityCount(userId, "miniapp", "lg-plain")).isZero();
        assertThat(silentUserId("lg-plain")).isEqualTo(-1L);
        // 纯密码登录不该碰版本号——否则在另一台设备上登录会把手上这台踢下去
        assertThat(tokenVersionOf(userId)).isEqualTo(version);
        assertThat(JsonPath.<Number>read(callAuth(get("/api/me"), token, null), "$.data.id").longValue())
                .isEqualTo(userId);
    }

    @Test
    @DisplayName("密码登录勾选「绑定当前微信」：新微信免密进入，旧微信与旧 token 一起失效")
    void passwordLoginCanBindCurrentWechat() throws Exception {
        createPasswordOnlyUser("pwloginbind", "Family2026");
        String oldToken = passwordLogin("pwloginbind", "Family2026");
        long userId = userIdOf(oldToken);

        // 先当作"原来那台手机"绑好老微信
        callAuth(post("/api/me/bind-wechat"), oldToken, "{\"code\":\"mock:lg-old\"}");
        assertThat(silentUserId("lg-old")).isEqualTo(userId);

        // 新手机上用密码登录，勾上"绑定当前微信"
        String bound = call(post("/api/auth/login/password"),
                "{\"username\":\"pwloginbind\",\"password\":\"Family2026\","
                        + "\"bindWechatCode\":\"mock:lg-new|lg-new-union\"}");
        String fresh = JsonPath.read(bound, "$.data.token");

        assertThat(userIdOf(fresh)).isEqualTo(userId);
        assertThat(activeIdentityCount(userId, "miniapp", "lg-new")).isEqualTo(1);
        assertThat(silentUserId("lg-new")).isEqualTo(userId);
        // 旧微信失去入口，原来那张 token 也被版本号踢掉——绑定走的是换绑，不是追加
        assertThat(silentUserId("lg-old")).isEqualTo(-1L);
        String rejected = callExpect(get("/api/me"), 401, oldToken, null);
        assertThat(JsonPath.<Number>read(rejected, "$.code").intValue()).isEqualTo(2003);
    }

    @Test
    @DisplayName("勾了绑定但这个微信已绑别人账号：整次登录失败 5013，不能静默跳过")
    void passwordLoginBindConflictFails() throws Exception {
        createPasswordOnlyUser("pwloginconfA", "Family2026");
        createPasswordOnlyUser("pwloginconfB", "Family2026");
        String tokenA = passwordLogin("pwloginconfA", "Family2026");
        callAuth(post("/api/me/bind-wechat"), tokenA, "{\"code\":\"mock:lg-taken\"}");

        String conflict = callExpect(post("/api/auth/login/password"), 409,
                "{\"username\":\"pwloginconfB\",\"password\":\"Family2026\","
                        + "\"bindWechatCode\":\"mock:lg-taken\"}");
        assertThat(JsonPath.<Number>read(conflict, "$.code").intValue()).isEqualTo(5013);
        // A 的绑定没被破坏
        assertThat(activeIdentityCount(userIdOf(tokenA), "miniapp", "lg-taken")).isEqualTo(1);
    }

    @Test
    @DisplayName("/api/me 的 isAdmin 跟着角色走（前端只靠它决定画不画管理员专区）")
    void meExposesAdminFlag() throws Exception {
        createPasswordOnlyUser("pwadminflag", "Family2026");
        String token = passwordLogin("pwadminflag", "Family2026");
        long userId = userIdOf(token);

        assertThat(JsonPath.<Boolean>read(callAuth(get("/api/me"), token, null), "$.data.isAdmin"))
                .isFalse();

        jdbc.update("INSERT INTO sys_user_role(user_id, role_id, granted_at, deleted_seq) "
                        + "SELECT ?, id, ?, 0 FROM sys_role WHERE role_code = 'ROLE_ADMIN' AND deleted_seq = 0",
                userId, System.currentTimeMillis());

        assertThat(JsonPath.<Boolean>read(callAuth(get("/api/me"), token, null), "$.data.isAdmin"))
                .isTrue();
    }

    // ------------------------------------------------------------------ 辅助

    private String passwordLogin(String username, String password) throws Exception {
        String body = call(post("/api/auth/login/password"),
                "{\"username\":\"" + username + "\",\"password\":\"" + password + "\"}");
        return JsonPath.read(body, "$.data.token");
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

    private int activeIdentityCount(long userId, String provider, String openidFragment) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM sys_user_identity "
                        + "WHERE user_id = ? AND provider = ? AND identifier LIKE ? AND deleted_seq = 0",
                Integer.class, userId, provider, "%" + openidFragment);
    }
}
