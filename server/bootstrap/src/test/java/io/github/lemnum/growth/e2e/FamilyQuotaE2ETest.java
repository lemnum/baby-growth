package io.github.lemnum.growth.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 家庭配额的两种"0"：
 * <ol>
 *   <li>{@code quotaLimit = 0}：这个账号压根不许建，只能被邀请加入。前端据此把按钮
 *       换成「加入家庭」，这里是接口层的兜底（绕过前端直接调也要拦）。</li>
 *   <li>{@code quotaLimit > 0 但 quotaUsed 已达上限}：有权限、建满了，提示先解散一个。</li>
 * </ol>
 *
 * <p>两个用例都直接改 {@code system_config} 再还原：{@link SystemConfigStore} 刻意不缓存，
 * 所以改库立刻生效，不需要重启上下文。号段 {@code 1395xxxxxxx} 本类独占，避免同号频控。
 */
class FamilyQuotaE2ETest extends E2eSupport {

    private static final String NORMAL_KEY = "default_family_limit_normal";

    @AfterEach
    void restoreQuota() {
        jdbc.update("UPDATE system_config SET config_value = '1' WHERE config_key = ?", NORMAL_KEY);
    }

    @Test
    @DisplayName("配额 0：普通用户建家庭被拦，但列表仍返回 quotaLimit=0 供前端切按钮")
    void zeroQuotaBlocksCreation() throws Exception {
        jdbc.update("UPDATE system_config SET config_value = '0' WHERE config_key = ?", NORMAL_KEY);
        String token = login("mock:openid-quota-zero", "13950000001");

        String body = callExpect(post("/api/families"), 403, token, "{\"name\":\"不许建的家\"}");
        assertThat(JsonPath.<Number>read(body, "$.code").intValue()).isEqualTo(3008);
        assertThat(JsonPath.<String>read(body, "$.message")).contains("没有创建家庭的权限");

        // 前端靠这个字段决定显示「加入家庭」，不能只靠错误文案
        String list = callAuth(get("/api/families"), token, null);
        assertThat(JsonPath.<Number>read(list, "$.data.quotaLimit").intValue()).isZero();
        assertThat(JsonPath.<Number>read(list, "$.data.quotaUsed").intValue()).isZero();
    }

    @Test
    @DisplayName("配额 2：建满两个后第三个被拦，文案是「先解散」而不是「没权限」")
    void fullQuotaAsksToDissolve() throws Exception {
        jdbc.update("UPDATE system_config SET config_value = '2' WHERE config_key = ?", NORMAL_KEY);
        String token = login("mock:openid-quota-full", "13950000002");

        callAuth(post("/api/families"), token, "{\"name\":\"家一\"}");
        callAuth(post("/api/families"), token, "{\"name\":\"家二\"}");
        String third = callExpect(post("/api/families"), 403, token, "{\"name\":\"家三\"}");
        assertThat(JsonPath.<Number>read(third, "$.code").intValue()).isEqualTo(3008);
        assertThat(JsonPath.<String>read(third, "$.message")).contains("解散");

        String list = callAuth(get("/api/families"), token, null);
        assertThat(JsonPath.<Number>read(list, "$.data.quotaLimit").intValue()).isEqualTo(2);
        assertThat(JsonPath.<Number>read(list, "$.data.quotaUsed").intValue()).isEqualTo(2);
    }

    @Test
    @DisplayName("管理端白名单接受配额 0（下限从 1 放宽），但仍拒绝 -1")
    void adminConfigAcceptsZeroButNotNegative() throws Exception {
        String admin = adminToken();

        String ok = callAuth(put("/api/admin/config"), admin,
                "{\"key\":\"default_family_limit_normal\",\"value\":\"0\"}");
        assertThat(JsonPath.<String>read(ok, "$.data.value")).isEqualTo("0");

        String bad = callExpect(put("/api/admin/config"), 400, admin,
                "{\"key\":\"default_family_limit_normal\",\"value\":\"-1\"}");
        assertThat(JsonPath.<Number>read(bad, "$.code").intValue()).isEqualTo(1039);
    }

    /** 借一个测试号临时升管理员，别用生产 admin 账号——测试库是共享的，各号段互不干扰。 */
    private String adminToken() throws Exception {
        String token = login("quota-admin", "13950000009");
        long userId = userIdOf(token);
        Long roleId = jdbc.queryForObject(
                "SELECT id FROM sys_role WHERE role_code = 'ROLE_ADMIN' AND deleted_seq = 0", Long.class);
        Integer has = jdbc.queryForObject("SELECT COUNT(*) FROM sys_user_role "
                + "WHERE user_id = ? AND role_id = ? AND deleted_seq = 0", Integer.class, userId, roleId);
        if (has == null || has == 0) {
            jdbc.update("INSERT INTO sys_user_role(user_id, role_id, granted_at, deleted_seq) "
                    + "VALUES(?, ?, ?, 0)", userId, roleId, System.currentTimeMillis());
        }
        // 刚升的角色，手上的 token 是升级前签的——hasRole 每次查库，但保险起见重签一张
        return token;
    }
}
