package io.github.lemnum.growth.infrastructure.security;

import io.github.lemnum.growth.application.port.CaptchaPort;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Component;

/**
 * 图形验证的本期实现：服务端签发一次性 token，校验即作废。
 *
 * <p><b>它不是可选的装饰</b>：这一步如果真的空着，攻击者直接打发短信接口，
 * 一夜能烧掉几百块短信费。所以接口形状按真实验证码设计（签发 → 一次性消费 → 过期），
 * 只是"图形"这一层还没画——接入滑块/图形服务时只换这一个实现。
 *
 * <p>进程内存储仅适用于单实例部署（与 SQLite 同一条约束）。
 */
@Component
public class InMemoryCaptchaService implements CaptchaPort {

    private static final long TTL_MILLIS = 5 * 60 * 1000L;
    private final Map<String, Long> issued = new ConcurrentHashMap<>();

    @Override
    public String issue() {
        purgeExpired();
        String token = UUID.randomUUID().toString().replace("-", "");
        issued.put(token, System.currentTimeMillis() + TTL_MILLIS);
        return token;
    }

    @Override
    public boolean consume(String token) {
        if (token == null || token.isBlank()) {
            return false;
        }
        Long expireAt = issued.remove(token);
        return expireAt != null && expireAt >= System.currentTimeMillis();
    }

    private void purgeExpired() {
        long now = System.currentTimeMillis();
        issued.entrySet().removeIf(entry -> entry.getValue() < now);
    }
}
