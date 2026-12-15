package io.github.lemnum.growth.config;

import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 全局时钟。
 *
 * <p>时间全部由应用层生成并写入 {@code INTEGER}（UTC 毫秒），不用 SQLite 的 {@code strftime('now')}：
 * 单一时钟源，避免应用与数据库时钟漂移导致"补录"和游标翻页错乱。
 *
 * <p>注入 {@link Clock} 而不是到处 {@code System.currentTimeMillis()}，是为了测试能固定时间。
 */
@Configuration(proxyBeanMethods = false)
public class ClockConfig {

    @Bean
    public Clock clock() {
        return Clock.systemUTC();
    }
}
