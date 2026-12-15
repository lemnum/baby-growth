package io.github.lemnum.growth.infrastructure.integration.notification;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.lemnum.growth.application.notification.ClientContext;
import io.github.lemnum.growth.application.notification.NotificationScene;
import io.github.lemnum.growth.application.port.NotificationSender;
import io.github.lemnum.growth.infrastructure.integration.wechat.WechatAccessToken;
import io.github.lemnum.growth.infrastructure.integration.wechat.WechatApi;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * 订阅消息 page 字段：带定位参数就跳日记详情页，缺参或非法值就不填（落首页），
 * 避免把坏路径发给微信换回 41030。
 */
class WechatSubscribeMessageSenderTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Duration TIMEOUT = Duration.ofSeconds(1);

    private final FakeApi api = new FakeApi();
    private final WechatAccessToken token = new WechatAccessToken(api, "appid", "secret", TIMEOUT);
    private final WechatSubscribeMessageSender sender = new WechatSubscribeMessageSender(
            token, api,
            Map.of(NotificationScene.DIARY_PUBLISHED, "tmpl-diary",
                    NotificationScene.INTERACTION_DIGEST, "tmpl-digest"),
            TIMEOUT);

    @Test
    @DisplayName("带 familyId/diaryId：填 page 跳日记详情页")
    void pageFilledWhenDiaryLocatorPresent() {
        Map<String, String> payload = basePayload("diary_published");
        payload.put("familyId", "12");
        payload.put("diaryId", "34");

        NotificationSender.Result result = sender.send(request(NotificationScene.DIARY_PUBLISHED, payload));

        assertThat(result.sent()).isTrue();
        JsonNode body = sentBody();
        assertThat(body.path("page").asString(""))
                .isEqualTo("pages/diary/diary?familyId=12&diaryId=34");
        assertThat(body.path("miniprogram_state").asString("")).isEqualTo("trial");
    }

    @Test
    @DisplayName("缺定位参数：不填 page（卡片落首页）")
    void pageOmittedWhenLocatorMissing() {
        Map<String, String> payload = basePayload("interaction_digest");

        NotificationSender.Result result = sender.send(request(NotificationScene.INTERACTION_DIGEST, payload));

        assertThat(result.sent()).isTrue();
        JsonNode body = sentBody();
        assertThat(body.has("page")).isFalse();
        assertThat(body.path("miniprogram_state").asString("")).isEqualTo("trial");
    }

    @Test
    @DisplayName("定位参数非正整数：同样不填 page")
    void pageOmittedWhenLocatorInvalid() {
        Map<String, String> payload = basePayload("diary_published");
        payload.put("familyId", "12;drop");
        payload.put("diaryId", "34");

        NotificationSender.Result result = sender.send(request(NotificationScene.DIARY_PUBLISHED, payload));

        assertThat(result.sent()).isTrue();
        assertThat(sentBody().has("page")).isFalse();
    }

    private static Map<String, String> basePayload(String remark) {
        Map<String, String> payload = new HashMap<>();
        payload.put("authorName", "爸爸");
        payload.put("content", "宝宝：公园玩");
        payload.put("occurredAt", "2026-12-15 14:00:00");
        payload.put("remark", remark);
        return payload;
    }

    private static NotificationSender.NotificationRequest request(NotificationScene scene,
                                                                 Map<String, String> payload) {
        return new NotificationSender.NotificationRequest(
                1L, scene, "openid-123", payload,
                new ClientContext(ClientContext.ClientPlatform.MINIAPP,
                        ClientContext.AppEnv.TRIAL, "1.2.0"),
                "dedupe-" + scene.key());
    }

    /** 取最后一次以 subscribe/send 发出的请求体。 */
    private JsonNode sentBody() {
        String raw = api.sendBodies.get(api.sendBodies.size() - 1);
        return MAPPER.readTree(raw);
    }

    private static final class FakeApi extends WechatApi {
        private final List<String> sendBodies = new ArrayList<>();

        @Override
        public String post(String url, String body, Duration timeout) {
            if (url.contains("stable_token")) {
                return "{\"access_token\":\"tok\",\"expires_in\":7200}";
            }
            sendBodies.add(body);
            return "{\"errcode\":0,\"errmsg\":\"ok\"}";
        }
    }
}
