package com.babygrowth.infrastructure.integration;

import com.babygrowth.application.audit.PolicyAuditPort;
import com.babygrowth.application.config.RuntimeEnv;
import com.babygrowth.application.port.AuditPort;
import com.babygrowth.application.port.SystemConfigPort;
import com.babygrowth.infrastructure.integration.tencent.TencentAuditClient;
import com.babygrowth.infrastructure.integration.wechat.WechatAuditClient;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

/**
 * 内容审核实现的运行时选择。
 *
 * <p>三个实现（mock / tencent / wechat）必须都进 native 镜像，启动时按 env 选。
 * 用 {@code @ConditionalOnProperty} 的话，编译机默认 {@code AUDIT_PROVIDER=mock}，
 * AOT 只保留 mock，线上切 tencent/wechat 会直接没有 AuditPort（或继续裸奔）。
 */
@Configuration(proxyBeanMethods = false)
public class AuditPortConfig {

    @Bean
    public AuditPort auditPort(Environment env,
                               SystemConfigPort systemConfig,
                               @Value("${app.audit.tencent.timeout-ms:3000}") long timeoutMs,
                               @Value("${app.audit.tencent.image-timeout-ms:5000}") long imageTimeoutMs,
                               @Value("${app.audit.wechat.scene:4}") int wechatScene,
                               @Value("${app.audit.wechat.timeout-ms:3000}") long wechatTimeoutMs) {
        String provider = RuntimeEnv.switchValue(env, "app.audit.provider", "AUDIT_PROVIDER", "mock");
        AuditPort real;
        if ("tencent".equalsIgnoreCase(provider)) {
            real = new TencentAuditClient(
                    RuntimeEnv.value(env, "app.audit.tencent.secret-id", "AUDIT_SECRET_ID"),
                    RuntimeEnv.value(env, "app.audit.tencent.secret-key", "AUDIT_SECRET_KEY"),
                    RuntimeEnv.value(env, "app.audit.tencent.region", "AUDIT_REGION"),
                    RuntimeEnv.value(env, "app.audit.tencent.biz-type", "AUDIT_BIZ_TYPE"),
                    RuntimeEnv.value(env, "app.audit.tencent.image-biz-type", "AUDIT_IMAGE_BIZ_TYPE"),
                    timeoutMs,
                    imageTimeoutMs);
        } else if ("wechat".equalsIgnoreCase(provider)) {
            real = new WechatAuditClient(
                    RuntimeEnv.value(env, "app.wechat.appid", "WECHAT_APPID"),
                    RuntimeEnv.value(env, "app.wechat.secret", "WECHAT_SECRET"),
                    wechatScene,
                    wechatTimeoutMs);
        } else {
            real = new MockAuditClient(
                    RuntimeEnv.value(env, "app.audit.mock-verdict", "AUDIT_MOCK_VERDICT"));
        }
        // 策略开关包在最外层：运行期改 system_config 立即生效；选型仍是启动期的事。
        return new PolicyAuditPort(real, systemConfig);
    }
}
