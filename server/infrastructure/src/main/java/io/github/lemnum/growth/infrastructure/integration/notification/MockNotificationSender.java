package io.github.lemnum.growth.infrastructure.integration.notification;

import io.github.lemnum.growth.application.notification.NotificationScene;
import io.github.lemnum.growth.application.port.NotificationSender;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 通知的本地假实现：默认启用，不请求微信。
 *
 * <p>配 {@code WECHAT_NOTIFY_MOCK=false} 且提供 AppID/Secret/模板 ID 后才走真微信。
 * 这样本地开发与自动化测试不需要任何凭据，也不会误发消息给真实用户。
 */
public class MockNotificationSender implements NotificationSender {

    private static final Logger log = LoggerFactory.getLogger(MockNotificationSender.class);

    @Override
    public String channel() {
        return CHANNEL_MINIAPP;
    }

    @Override
    public Result send(NotificationRequest request) {
        log.info("[mock通知] userId={} scene={} openid={} payload={} state={}",
                request.userId(), request.scene().key(), mask(request.recipient()),
                request.payload(), request.context().envValue());
        return Result.ok();
    }

    private static String mask(String openid) {
        if (openid == null || openid.length() <= 6) {
            return "***";
        }
        return openid.substring(0, 4) + "***" + openid.substring(openid.length() - 2);
    }
}
