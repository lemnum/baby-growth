package io.github.lemnum.growth.e2e;

import io.github.lemnum.growth.application.port.SmsPort;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

/**
 * 把短信端口换成"能读出来"的假实现。
 *
 * <p>生产/本地用的 {@code LoggingSmsSender} 只打日志，测试拿不到验证码；
 * 这里把码留在内存里，登录辅助方法直接读。
 *
 * <p>单独的 {@code @TestConfiguration} + 各测试类显式 {@code @Import}：
 * 靠"嵌套类自动发现"在多测试类之间不可靠（父类里的嵌套配置不会被扫描），
 * 显式导入省掉一整类难查的"为什么我的 Bean 没生效"。
 */
@TestConfiguration
public class CapturingSmsConfig {

    private static final Map<String, String> CODES = new ConcurrentHashMap<>();

    @Bean
    @Primary
    public SmsPort capturingSmsSender() {
        return (phone, code) -> CODES.put(phone, code);
    }

    public static String code(String phone) {
        return CODES.get(phone);
    }
}
