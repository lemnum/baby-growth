package com.babygrowth.infrastructure.security;

import com.babygrowth.application.config.RuntimeEnv;
import com.babygrowth.application.port.TokenPort;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.Optional;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * HMAC-SHA256 签名的无状态 token：{@code userId.expireAt.signature}。
 *
 * <p>无状态是有意的：SQLite 单实例下再加一张 token 表，等于给每次请求多一次读库；
 * 而"退出登录"只需要前端丢弃 token，服务端失效靠过期时间兜底。
 *
 * <p>签名的比对必须用 {@link MessageDigest#isEqual}（常量时间），
 * 用 {@code equals} 会因为提前返回而泄漏前缀匹配长度，属于可被逐字节爆破的经典错误。
 */
@Component
public class HmacTokenService implements TokenPort {

    private static final Logger log = LoggerFactory.getLogger(HmacTokenService.class);
    private static final String ALGORITHM = "HmacSHA256";

    private final SecretKeySpec key;
    private final long ttlMillis;

    public HmacTokenService(@Value("${app.token.secret}") String secret,
                            @Value("${app.token.ttl-seconds:604800}") long ttlSeconds) {
        // native 下 @Value 会被 AOT 固化成编译期的默认值；TOKEN_SECRET 必须在运行时从 env 取，
        // 否则线上会拿 local-dev-secret-change-me 签 token——等于任何人都能伪造登录态。
        String effective = RuntimeEnv.orEnv(secret, "TOKEN_SECRET");
        if (effective == null || effective.length() < 16) {
            throw new IllegalStateException("app.token.secret 至少 16 个字符，生产用环境变量覆盖");
        }
        this.key = new SecretKeySpec(effective.getBytes(StandardCharsets.UTF_8), ALGORITHM);
        this.ttlMillis = ttlSeconds * 1000L;
    }

    @Override
    public String issue(long userId) {
        long expireAt = System.currentTimeMillis() + ttlMillis;
        String payload = userId + "." + expireAt;
        return payload + "." + sign(payload);
    }

    @Override
    public Optional<Long> verify(String token) {
        if (token == null || token.isBlank()) {
            return Optional.empty();
        }
        String[] parts = token.split("\\.");
        if (parts.length != 3) {
            return Optional.empty();
        }
        String payload = parts[0] + "." + parts[1];
        if (!MessageDigest.isEqual(sign(payload).getBytes(StandardCharsets.UTF_8),
                parts[2].getBytes(StandardCharsets.UTF_8))) {
            return Optional.empty();
        }
        try {
            if (Long.parseLong(parts[1]) < System.currentTimeMillis()) {
                return Optional.empty();
            }
            return Optional.of(Long.parseLong(parts[0]));
        } catch (NumberFormatException ex) {
            return Optional.empty();
        }
    }

    private String sign(String payload) {
        try {
            Mac mac = Mac.getInstance(ALGORITHM);
            mac.init(key);
            return Base64.getUrlEncoder().withoutPadding()
                    .encodeToString(mac.doFinal(payload.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception ex) {
            // 密钥或算法问题是启动期的配置问题，不该在请求线程里兜
            log.error("token 签名失败", ex);
            throw new IllegalStateException("token 签名失败", ex);
        }
    }
}
