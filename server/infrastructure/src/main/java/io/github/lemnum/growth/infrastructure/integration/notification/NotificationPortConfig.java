package io.github.lemnum.growth.infrastructure.integration.notification;

import io.github.lemnum.growth.application.config.RuntimeEnv;
import io.github.lemnum.growth.application.notification.NotificationScene;
import io.github.lemnum.growth.application.port.NotificationSender;
import io.github.lemnum.growth.infrastructure.integration.wechat.WechatAccessToken;
import io.github.lemnum.growth.infrastructure.integration.wechat.WechatApi;
import java.time.Duration;
import java.util.EnumMap;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

/**
 * 通知发送实现的运行时选择（对齐 WechatPortConfig 的范式）。
 *
 * <p>默认 mock：本地开发与测试不需要任何凭据，也不会误发消息。
 * 生产用 {@code WECHAT_NOTIFY_MOCK=false} + 环境变量注入 AppID/Secret/三个模板 ID。
 * 凭据不从 Spring 属性读（AOT 会固化），只走环境变量 + RuntimeEnv。
 */
@Configuration(proxyBeanMethods = false)
public class NotificationPortConfig {

    @Bean
    public NotificationSender notificationSender(Environment env,
                                                 @Value("${app.wechat.notify-timeout-ms:3000}") long timeoutMs) {
        if (RuntimeEnv.switchOn(env, "app.wechat.notify-mock", "WECHAT_NOTIFY_MOCK", true)) {
            return new MockNotificationSender();
        }
        String appid = RuntimeEnv.value(env, "app.wechat.appid", "WECHAT_APPID");
        String secret = RuntimeEnv.value(env, "app.wechat.secret", "WECHAT_SECRET");
        String diaryTmpl = RuntimeEnv.value(env, "app.notification.tmpl-diary-published",
                "WECHAT_TMPL_DIARY_PUBLISHED");
        String digestTmpl = RuntimeEnv.value(env, "app.notification.tmpl-interaction-digest",
                "WECHAT_TMPL_INTERACTION_DIGEST");
        if (appid.isBlank() || secret.isBlank() || diaryTmpl.isBlank() || digestTmpl.isBlank()) {
            throw new IllegalStateException(
                    "WECHAT_NOTIFY_MOCK=false 时必须配置 WECHAT_APPID/WECHAT_SECRET 与模板 ID");
        }

        WechatApi api = new WechatApi();
        Duration timeout = Duration.ofMillis(timeoutMs);
        WechatAccessToken token = new WechatAccessToken(api, appid, secret, timeout);
        Map<NotificationScene, String> templates = new EnumMap<>(NotificationScene.class);
        templates.put(NotificationScene.DIARY_PUBLISHED, diaryTmpl);
        templates.put(NotificationScene.INTERACTION_DIGEST, digestTmpl);
        return new WechatSubscribeMessageSender(token, api, templates, timeout);
    }
}
