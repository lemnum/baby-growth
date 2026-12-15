package io.github.lemnum.growth.infrastructure.integration.wechat;

import io.github.lemnum.growth.application.config.RuntimeEnv;
import io.github.lemnum.growth.application.port.WechatPort;
import io.github.lemnum.growth.infrastructure.integration.MockWechatClient;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

/**
 * 微信登录实现的运行时选择。
 *
 * <p><b>为什么不用 {@code @ConditionalOnProperty}</b>：条件在 AOT 阶段就被求值。
 * 编译机上没有 {@code WECHAT_MOCK=false}，默认 true，于是 native 镜像里只固化了
 * {@link MockWechatClient}，线上再注入 {@code WECHAT_MOCK=false} 也换不掉——
 * 表现是所有人登录都走 mock，或拿不到真实 openid。
 *
 * <p>这里把选择放到运行时 {@code @Bean} 方法里：镜像同时包含两个实现，启动时按 env 决定。
 */
@Configuration(proxyBeanMethods = false)
public class WechatPortConfig {

    @Bean
    public WechatPort wechatPort(Environment env,
                                 @Value("${app.wechat.login-timeout-ms:3000}") long timeoutMs) {
        if (RuntimeEnv.switchOn(env, "app.wechat.mock", "WECHAT_MOCK", true)) {
            return new MockWechatClient();
        }
        String appid = RuntimeEnv.value(env, "app.wechat.appid", "WECHAT_APPID");
        String secret = RuntimeEnv.value(env, "app.wechat.secret", "WECHAT_SECRET");
        if (appid.isBlank() || secret.isBlank()) {
            throw new IllegalStateException(
                    "WECHAT_MOCK=false 时必须配置 WECHAT_APPID 与 WECHAT_SECRET");
        }
        return new WechatLoginClient(new WechatLoginClient.Config(
                appid, secret, Duration.ofMillis(timeoutMs)));
    }
}
