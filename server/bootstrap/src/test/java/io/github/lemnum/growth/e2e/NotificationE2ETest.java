package io.github.lemnum.growth.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import com.jayway.jsonpath.JsonPath;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * 通知链路端到端：验证偏好开关、授权记配额、拒绝不记次数、授权上下文落库。
 *
 * <p>默认 mock sender（不需凭据），所以能真实验证"授权→配额"的台账逻辑。
 */
class NotificationE2ETest extends E2eSupport {

    private static final String CHANNEL = "miniapp_subscribe";
    private static final String URL = "/api/me/notification/preferences?channel=" + CHANNEL;

    @SuppressWarnings("unchecked")
    private Map<String, Object> item(String body, String sceneKey) {
        List<Map<String, Object>> items = JsonPath.read(body, "$.data.items");
        return items.stream()
                .filter(it -> sceneKey.equals(it.get("sceneKey")))
                .findFirst().orElseThrow();
    }

    @Test
    void preferencesGrantAndHeaderRouting() throws Exception {
        String token = login("notify-openid-1", "13160000001");

        // 1) 初始偏好：两个场景都有，配额为 0（表无行时按场景补齐默认值）
        String body = callAuth(get(URL), token, null);
        List<Map<String, Object>> items = JsonPath.read(body, "$.data.items");
        assertThat(items).hasSize(2);
        assertThat(item(body, "diary_published").get("remaining")).isEqualTo(0);
        assertThat(item(body, "interaction_digest").get("enabled")).isEqualTo(false);

        // 2) 开开关：enabled 变 true，配额不变（开关与配额分家）
        String switched = callAuth(put(URL)
                .contentType("application/json")
                .content("{\"items\":[{\"sceneKey\":\"diary_published\",\"enabled\":true}]}"),
                token, null);
        assertThat(item(switched, "diary_published").get("enabled")).isEqualTo(true);
        assertThat(item(switched, "diary_published").get("remaining")).isEqualTo(0);

        // 3) 授权 accept：配额 +1
        String granted = callAuth(post("/api/me/notification/grants?channel=" + CHANNEL)
                .contentType("application/json")
                .content("{\"context\":{\"platform\":\"miniapp\",\"env\":\"trial\",\"version\":\"1.0.0\"},"
                        + "\"grants\":[{\"sceneKey\":\"diary_published\",\"result\":\"accept\"}]}"),
                token, null);
        assertThat(item(granted, "diary_published").get("remaining")).isEqualTo(1);
        assertThat(item(granted, "diary_published").get("grantedTotal")).isEqualTo(1);

        // 4) reject 不记次数
        String rejected = callAuth(post("/api/me/notification/grants?channel=" + CHANNEL)
                .contentType("application/json")
                .content("{\"context\":{\"platform\":\"miniapp\",\"env\":\"prod\"},"
                        + "\"grants\":[{\"sceneKey\":\"diary_published\",\"result\":\"reject\"}]}"),
                token, null);
        assertThat(item(rejected, "diary_published").get("remaining")).isEqualTo(1);

        // 5) 授权那一刻的上下文固化为不可变快照（不被后续请求的 prod 覆盖）
        String grantedEnv = jdbc.queryForObject(
                "SELECT granted_env FROM notification_channel_binding WHERE channel = ?",
                String.class, CHANNEL);
        assertThat(grantedEnv).isEqualTo("trial");

        // 6) 授权时从登录身份解析出 openid 落到 binding——否则异步发送找不到接收人
        String externalRef = jdbc.queryForObject(
                "SELECT external_ref FROM notification_channel_binding WHERE channel = ?",
                String.class, CHANNEL);
        assertThat(externalRef).isEqualTo("notify-openid-1");
    }
}
