package io.github.lemnum.growth.infrastructure.integration.notification;

import io.github.lemnum.growth.application.port.NotificationRouter;
import io.github.lemnum.growth.application.port.NotificationSender;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/** 按 channel 路由到唯一发送实现。本期只有小程序订阅消息一个渠道。 */
@Component
public class NotificationRouterImpl implements NotificationRouter {

    private final Map<String, NotificationSender> senders;

    public NotificationRouterImpl(List<NotificationSender> senders) {
        this.senders = senders.stream()
                .collect(java.util.stream.Collectors.toMap(NotificationSender::channel, s -> s,
                        (a, b) -> a));
    }

    @Override
    public NotificationSender sender(String channel) {
        return senders.get(channel);
    }

    @Override
    public List<String> configuredChannels() {
        return List.copyOf(senders.keySet());
    }
}
