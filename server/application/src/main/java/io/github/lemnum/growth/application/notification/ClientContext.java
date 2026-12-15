package io.github.lemnum.growth.application.notification;

/**
 * 客户端上下文：通知路由所需的三个平台无关维度。
 *
 * <p>为什么把这个值对象放在 application 层，而不是让每个端口各收一个 {@code env} 字符串：
 * 服务端发消息时已经没有请求上下文（定时任务在 20:00 跑，用户早关了小程序），
 * 所以"用户最近一次从哪来、什么环境、什么版本"必须作为一个整体被持久化与读取。
 * 拆成散落的字符串参数，迟早有人在调用点漏传一个，静默走错版本。
 *
 * <p>三个字段都可伪造，<b>只用于路由 / 统计 / 兼容性，不参与鉴权</b>。
 */
public record ClientContext(ClientPlatform platform, AppEnv env, String version) {

    public enum ClientPlatform {
        MINIAPP, ANDROID, IOS, OHOS, H5, INTERNAL;

        public static ClientPlatform parse(String raw) {
            if (raw == null || raw.isBlank()) {
                return null;
            }
            try {
                return valueOf(raw.trim().toUpperCase());
            } catch (IllegalArgumentException ex) {
                return null;
            }
        }

        public String dbValue() {
            return name().toLowerCase();
        }
    }

    public enum AppEnv {
        DEV, TRIAL, PROD;

        public static AppEnv parse(String raw) {
            if (raw == null || raw.isBlank()) {
                return null;
            }
            try {
                return valueOf(raw.trim().toUpperCase());
            } catch (IllegalArgumentException ex) {
                return null;
            }
        }

        public String dbValue() {
            return name().toLowerCase();
        }
    }

    /** 缺 header 时的 fallback：兼容尚未注入 header 的旧客户端。 */
    public static ClientContext fallback() {
        return new ClientContext(ClientPlatform.MINIAPP, AppEnv.PROD, null);
    }

    /** 服务端内部调用（定时任务 / Admin / 健康检查）显式标记，避免与"缺 header"混淆。 */
    public static ClientContext internal() {
        return new ClientContext(ClientPlatform.INTERNAL, AppEnv.PROD, null);
    }

    public String platformValue() {
        return platform == null ? null : platform.dbValue();
    }

    public String envValue() {
        return env == null ? null : env.dbValue();
    }
}
