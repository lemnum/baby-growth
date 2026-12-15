package io.github.lemnum.growth.infrastructure.integration.aliyun;

import io.github.lemnum.growth.application.config.RuntimeEnv;
import io.github.lemnum.growth.application.port.SmsPort;
import io.github.lemnum.growth.infrastructure.integration.LoggingSmsSender;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.Base64;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

/**
 * 短信通道的运行时选择。
 *
 * <p>与 {@link io.github.lemnum.growth.infrastructure.integration.wechat.WechatPortConfig} 同理：
 * {@code @ConditionalOnProperty} 会在 native AOT 固化，编译机默认 {@code SMS_PROVIDER=log}，
 * 线上再注入 {@code aliyun} 也不会换成真实通道。这里改成启动时读 env。
 */
@Configuration(proxyBeanMethods = false)
public class SmsPortConfig {

    @Bean
    public SmsPort smsPort(Environment env,
                           Clock clock,
                           @Value("${app.sms.code-ttl-seconds:300}") int codeTtlSeconds,
                           @Value("${app.sms.aliyun.timeout-ms:3000}") long timeoutMs,
                           @Value("${app.sms.aliyun.daily-limit:100}") int dailyLimit) {
        String provider = RuntimeEnv.switchValue(env, "app.sms.provider", "SMS_PROVIDER", "log");
        if (!"aliyun".equalsIgnoreCase(provider)) {
            return new LoggingSmsSender();
        }
        return new AliyunSmsSender(
                RuntimeEnv.value(env, "app.sms.aliyun.access-key-id", "ALIYUN_SMS_ACCESS_KEY_ID"),
                RuntimeEnv.value(env, "app.sms.aliyun.access-key-secret", "ALIYUN_SMS_ACCESS_KEY_SECRET"),
                RuntimeEnv.value(env, "app.sms.aliyun.endpoint", "ALIYUN_SMS_ENDPOINT"),
                signName(env),
                RuntimeEnv.value(env, "app.sms.aliyun.template-code", "ALIYUN_SMS_TEMPLATE_CODE"),
                codeTtlSeconds,
                timeoutMs,
                dailyLimit,
                clock);
    }

    /**
     * 短信签名名。
     *
     * <p><b>非 ASCII 必须走 base64</b>：native 镜像里 {@code System.getenv} 按编译期 locale
     * 解码，容器没有 UTF-8 locale 时「恒创联众」会被解成乱码，日志里就是一片 {@code ?}，
     * 阿里云侧则报签名不存在。设 {@code LANG=C.UTF-8} 也救不回来——编码是 AOT 时定死的。
     *
     * <p>所以支持 {@code ALIYUN_SMS_SIGN_NAME_B64}（UTF-8 的 base64）：解出来是精确的原字符串，
     * 不依赖运行时 locale。纯 ASCII 的签名名仍可直接用 {@code ALIYUN_SMS_SIGN_NAME}。
     */
    private static String signName(Environment env) {
        String encoded = RuntimeEnv.value(env, "app.sms.aliyun.sign-name-b64", "ALIYUN_SMS_SIGN_NAME_B64");
        if (!encoded.isBlank()) {
            return new String(Base64.getDecoder().decode(encoded.trim()), StandardCharsets.UTF_8);
        }
        return RuntimeEnv.value(env, "app.sms.aliyun.sign-name", "ALIYUN_SMS_SIGN_NAME");
    }
}
