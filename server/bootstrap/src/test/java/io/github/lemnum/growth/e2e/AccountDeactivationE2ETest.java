package io.github.lemnum.growth.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 注销账号：软停用 + 立即失效 + 不动内容。
 *
 * <p>这个用例盯的是三件容易做错的事：
 * <ol>
 *   <li><b>token 是无状态的，撤不回</b>。只改库不校验，旧 token 还能用满 7 天——
 *       "注销"变成假动作。所以断言注销后旧 token 立刻 401，而不是"下次登录进不去"。</li>
 *   <li><b>注销 ≠ 删数据</b>。日记属于家庭，一个人注销不该带走家人的回忆。
 *       断言日记行还在、作者还是他。</li>
 *   <li><b>注销 ≠ 封号文案</b>。登录被拒时不能说"已停用，请联系管理员"，
 *       那会让自主注销的人以为自己被封了。</li>
 * </ol>
 */
class AccountDeactivationE2ETest extends E2eSupport {

    /** 独立号段，避免与其他用例的短信频控串扰（见 E2eSupport#login 的号段分配表）。 */
    private static final String PHONE = "13120000001";
    private static final String OPENID = "openid-deactivate-e2e";

    @Test
    @DisplayName("注销：账号停用、旧 token 立刻失效、日记仍留在家庭里")
    void deactivate() throws Exception {
        // 测试库是文件库、跨运行复用：上一次跑完这个账号已经是 disabled，
        // 不清回 active 的话，第二次跑会倒在第一步登不上。
        jdbc.update("UPDATE sys_user SET status = 'active', disabled_at = NULL WHERE id IN "
                + "(SELECT user_id FROM sys_user_identity WHERE provider = 'phone' AND identifier = ?)", PHONE);

        String token = login(OPENID, PHONE);
        long userId = userIdOf(token);
        long familyId = createFamily(token, "注销测试家庭");
        long childId = addChild(familyId, token, "宝宝");
        long diaryId = postDiaryId(familyId, token, childId, "注销前写的日记", null);

        // ---------- 1. 申请注销 ----------
        callAuth(post("/api/me/deactivate"), token, null);

        // ---------- 2. 库上是"软停用"：状态改了、起点记了、行还在 ----------
        assertThat(jdbc.queryForObject("SELECT status FROM sys_user WHERE id = ?", String.class, userId))
                .isEqualTo("disabled");
        assertThat(jdbc.queryForObject("SELECT disabled_at FROM sys_user WHERE id = ?", Long.class, userId))
                .as("disabled_at 是'十五个工作日内清数据'的起点，不能为空")
                .isNotNull();

        // ---------- 3. 旧 token 立刻失效：每个请求都过 AuthService.me 的 status 校验 ----------
        String me = callExpect(get("/api/me"), 401, token, null);
        assertThat(JsonPath.<Integer>read(me, "$.code")).isEqualTo(2001);
        // 不只是"我的"这一页：业务接口同样挡掉，否则前台还能翻日记
        String families = callExpect(get("/api/families"), 401, token, null);
        assertThat(JsonPath.<Integer>read(families, "$.code")).isEqualTo(2001);

        // ---------- 4. 也不能再登录（微信静默登录这条路） ----------
        String silent = callExpect(post("/api/auth/login/silent"), 403,
                "{\"code\":\"mock:" + OPENID + "\"}");
        assertThat(JsonPath.<Integer>read(silent, "$.code")).isEqualTo(3001);
        assertThat(JsonPath.<String>read(silent, "$.message")).contains("注销");

        // ---------- 5. 内容没被删：日记还在，作者还是他 ----------
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM diary WHERE id = ? AND deleted_seq = 0", Integer.class, diaryId))
                .as("注销不该删掉家庭里的日记")
                .isEqualTo(1);
        assertThat(jdbc.queryForObject(
                "SELECT author_user_id FROM diary WHERE id = ?", Long.class, diaryId))
                .isEqualTo(userId);
    }
}
