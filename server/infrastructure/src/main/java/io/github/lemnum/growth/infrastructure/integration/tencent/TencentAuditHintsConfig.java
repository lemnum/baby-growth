package io.github.lemnum.growth.infrastructure.integration.tencent;

import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.ImportRuntimeHints;

/**
 * 腾讯云审核的 native hints 注册入口。
 *
 * <p>刻意做成独立的无条件配置类，不挂在 {@link TencentAuditClient} 上：后者带
 * {@code @ConditionalOnProperty}，AOT 在 mock 模式下会把它连同上面挂的 hints 一起裁掉，
 * 那么"用 tencent 重编"时就拿不到 hints 了。这里无条件注册，编哪种模式都带上。
 */
@Configuration(proxyBeanMethods = false)
@ImportRuntimeHints(TencentAuditRuntimeHints.class)
public class TencentAuditHintsConfig {
}
