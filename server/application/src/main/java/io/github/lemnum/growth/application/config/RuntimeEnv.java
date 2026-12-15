package io.github.lemnum.growth.application.config;

import org.springframework.core.env.Environment;

/**
 * 运行时配置读取。
 *
 * <p><b>为什么不能只靠 {@code @Value}</b>：GraalVM native 在 AOT 阶段会把占位符求值并固化。
 * 编译机上没有线上密钥，于是 {@code ${WECHAT_SECRET:}} 被固化成空串（有默认值的则固化成默认值），
 * 运行时再注入环境变量也读不到。表现是镜像能起、但登录/审核/短信全部按"未配置"运行。
 *
 * <p>因此所有密钥、appid、开关都从这里读：<b>环境变量优先</b>，没有才回落到 Spring 已解析的值。
 * JVM 模式下两者等价（Spring 本来就会让 env 覆盖 yml），native 模式下这是唯一能拿到线上配置的路。
 *
 * <p>约定：<b>永远不要让默认值看起来像可用配置</b>。缺失时返回空串，由各实现构造时显式失败，
 * 而不是拿 {@code local-dev} 之类的占位值跑起来。
 */
public final class RuntimeEnv {

    private RuntimeEnv() {
    }

    /** 环境变量优先；没有再回落到已解析值。返回值永不为 null。 */
    public static String orEnv(String resolved, String envKey) {
        String value = System.getenv(envKey);
        if (value != null && !value.isBlank()) {
            return value;
        }
        return resolved == null ? "" : resolved;
    }

    /** 环境变量优先；没有再回落到 Spring 属性。返回值永不为 null。 */
    public static String value(Environment env, String propertyKey, String envKey) {
        String fromEnv = System.getenv(envKey);
        if (fromEnv != null && !fromEnv.isBlank()) {
            return fromEnv;
        }
        return env == null ? "" : env.getProperty(propertyKey, "");
    }

    /**
     * 开关类配置：环境变量优先，其次 Spring 属性（本地 yml）。
     *
     * <p>开关必须单独走这里：{@code @ConditionalOnProperty} 会在 AOT 阶段被求值，
     * 线上把 {@code WECHAT_MOCK=false} 注入进去也换不掉编译期选中的假实现。
     */
    public static String switchValue(Environment env, String propertyKey, String envKey, String fallback) {
        String value = System.getenv(envKey);
        if (value != null && !value.isBlank()) {
            return value;
        }
        return env == null ? fallback : env.getProperty(propertyKey, fallback);
    }

    /** 同上，布尔语义。无法识别时用 fallback，避免把拼错的值当成 false。 */
    public static boolean switchOn(Environment env, String propertyKey, String envKey, boolean fallback) {
        String value = switchValue(env, propertyKey, envKey, Boolean.toString(fallback));
        if ("true".equalsIgnoreCase(value)) {
            return true;
        }
        if ("false".equalsIgnoreCase(value)) {
            return false;
        }
        return fallback;
    }
}
