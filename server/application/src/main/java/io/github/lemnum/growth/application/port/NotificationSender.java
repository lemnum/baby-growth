package io.github.lemnum.growth.application.port;

import io.github.lemnum.growth.application.notification.ClientContext;
import io.github.lemnum.growth.application.notification.NotificationScene;
import java.util.Map;

/**
 * 通知出站端口：把一条场景消息投递到某个渠道。
 *
 * <p>用例只依赖这个接口，不认识微信。真实现（{@code WechatSubscribeMessageSender}）与
 * mock 实现各自把领域 payload 翻译成渠道字段、把渠道错误码翻译成 {@link Result#status()}。
 * 将来接 App push 只需再加一个实现，用例一行不改。
 */
public interface NotificationSender {

    String CHANNEL_MINIAPP = "miniapp_subscribe";

    /** 本实现负责的渠道标识，供路由器选择。 */
    String channel();

    Result send(NotificationRequest request);

    /**
     * @param recipient  外部接收人标识（微信 openid / App push token），领域层不关心是哪种
     * @param payload    类型化内容（subject / summary / occurredAt ...），非渠道模板字段
     * @param context    发送时的客户端上下文，适配器据此选版本参数
     */
    record NotificationRequest(long userId, NotificationScene scene, String recipient,
                               Map<String, String> payload, ClientContext context,
                               String dedupeKey) {
    }

    /** 统一发送结果：用例只看 {@code status}，不看渠道原始码。 */
    record Result(Status status, String rawCode, String rawMessage) {

        public static Result ok() {
            return new Result(Status.SENT, "0", "ok");
        }

        public static Result failed(Status status, String rawCode, String rawMessage) {
            return new Result(status, rawCode, rawMessage);
        }

        public boolean sent() {
            return status == Status.SENT;
        }
    }

    enum Status {
        SENT,               // 成功：坐实坑位
        NO_QUOTA,           // 用户未订阅 / 次数用完：回补配额
        INVALID_RECIPIENT,  // 接收人无效 / 配置错误：不回补
        TRANSIENT,          // token 失效 / 网络异常：回补，下一轮重试
        PERMANENT           // 参数错误 / 敏感词：不回补，修内容
    }
}
