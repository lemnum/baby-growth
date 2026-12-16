package io.github.lemnum.growth.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 示例模式（demo）开关：公开入口配置 + 管理端在线切换。
 *
 * <p>守三条规则：
 * <ol>
 *   <li>{@code GET /api/auth/entry-config} 不鉴权：这时访客还没有 token，拿不到就看不到示例入口</li>
 *   <li>默认关闭；只有带 {@code config.registration.write} 的管理员能改，普通账号 403/3021</li>
 *   <li>值域只有 true / false（400/1039），改完立即反映到公开接口，不需要重启</li>
 * </ol>
 */
class DemoModeE2ETest extends E2eSupport {

    /** 号段 1335000xxx 归本类独占（见 E2eSupport 里的号段登记表）。 */
    private static final String ADMIN_PHONE = "13350000001";
    private static final String NORMAL_PHONE = "13350000002";

    @BeforeEach
    void resetDemoSwitch() {
        // 这一项没有种子行（缺省按 false），本类落库后必须删掉：测试库跨类共用，
        // 多出一行会让 MinimalLoopE2ETest 的 system_config 计数断言（16）失败
        jdbc.update("DELETE FROM system_config WHERE config_key = 'demo_mode_enabled'");
    }

    @AfterEach
    void restoreDemoSwitch() {
        jdbc.update("DELETE FROM system_config WHERE config_key = 'demo_mode_enabled'");
    }

    @Test
    @DisplayName("公开入口配置：无 token 可读，默认关闭")
    void entryConfigIsPublicAndOffByDefault() throws Exception {
        String body = call(get("/api/auth/entry-config"), null);
        assertThat(JsonPath.<Boolean>read(body, "$.data.demoEnabled")).isFalse();
    }

    @Test
    @DisplayName("管理端开关：管理员可改、立即生效，非法值被拒，普通账号改不了")
    void adminTogglesDemoMode() throws Exception {
        String admin = adminToken();
        String normal = login("dm-normal", NORMAL_PHONE);

        // 白名单里有这一项，白名单外/非法值仍 1039
        String list = callAuth(get("/api/admin/config"), admin, null);
        assertThat(JsonPath.<java.util.List<java.util.Map<String, Object>>>read(list, "$.data"))
                .anyMatch(item -> "demo_mode_enabled".equals(item.get("key"))
                        && "false".equals(item.get("value"))
                        && "bool".equals(item.get("valueType")));

        // 普通账号改不了（没有 config.registration.write）
        assertThat(codeOf(expectAs(put("/api/admin/config"), 403,
                "{\"key\":\"demo_mode_enabled\",\"value\":\"true\"}", normal))).isEqualTo(3021);

        // 非法值（bool 只认 true / false）
        assertThat(codeOf(expectAs(put("/api/admin/config"), 400,
                "{\"key\":\"demo_mode_enabled\",\"value\":\"1\"}", admin))).isEqualTo(1039);
        assertThat(JsonPath.<Boolean>read(call(get("/api/auth/entry-config"), null),
                "$.data.demoEnabled")).isFalse();

        // 打开后公开接口立即返回 true（不需要登录、不需要重启）
        String written = callAuth(put("/api/admin/config"), admin,
                "{\"key\":\"demo_mode_enabled\",\"value\":\"true\"}");
        assertThat(JsonPath.<String>read(written, "$.data.value")).isEqualTo("true");
        assertThat(JsonPath.<Boolean>read(call(get("/api/auth/entry-config"), null),
                "$.data.demoEnabled")).isTrue();

        // 再关回去
        callAuth(put("/api/admin/config"), admin,
                "{\"key\":\"demo_mode_enabled\",\"value\":\"false\"}");
        assertThat(JsonPath.<Boolean>read(call(get("/api/auth/entry-config"), null),
                "$.data.demoEnabled")).isFalse();
    }

    // ------------------------------------------------------------------ helpers

    /**
     * 断言失败响应。参数顺序是 {@code (期望状态, 请求体, token)}，与
     * AdminManagementE2ETest 保持一致；基座 callExpect 的参数顺序是 {@code (状态, token, 请求体)}。
     */
    private String expectAs(
            org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder builder,
            int httpStatus, String body, String token) throws Exception {
        return callExpect(builder, httpStatus, token, body);
    }

    private static int codeOf(String body) {
        return JsonPath.<Number>read(body, "$.code").intValue();
    }

    private String adminToken() throws Exception {
        String token = login("dm-admin", ADMIN_PHONE);
        long userId = userIdOf(token);
        Long roleId = jdbc.queryForObject(
                "SELECT id FROM sys_role WHERE role_code = 'ROLE_ADMIN' AND deleted_seq = 0", Long.class);
        Integer has = jdbc.queryForObject("SELECT COUNT(*) FROM sys_user_role "
                + "WHERE user_id = ? AND role_id = ? AND deleted_seq = 0", Integer.class, userId, roleId);
        if (has == null || has == 0) {
            jdbc.update("INSERT INTO sys_user_role(user_id, role_id, granted_at, deleted_seq) "
                    + "VALUES (?, ?, ?, 0)", userId, roleId, System.currentTimeMillis());
        }
        return token;
    }
}
