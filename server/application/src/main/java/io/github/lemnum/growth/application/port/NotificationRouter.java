package io.github.lemnum.growth.application.port;

import java.util.List;

/** 按 channel 找到对应的发送实现；未配置的渠道返回空，用例按"跳过"处理。 */
public interface NotificationRouter {

    NotificationSender sender(String channel);

    List<String> configuredChannels();
}
