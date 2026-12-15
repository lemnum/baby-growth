package io.github.lemnum.growth.infrastructure.security;

import io.github.lemnum.growth.application.config.RuntimeEnv;
import io.github.lemnum.growth.application.port.TokenPort;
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
 * HMAC-SHA256 签名的无状态 token：{@code userId.version.expireAt.signature}。
 *
 * <p>无状态是有意的：SQLite 单实例下再加一张 token 表，等于给每次请求多一次读库；
 * 而"退出登录"只需要前端丢弃 token，服务端失效靠过期时间兜底。
 *
 * <p><b>version 段</b>补上了"撤不回"这个缺口：换绑微信时把 {@code sys_user.token_version + 1}，
 * 旧 token 带着旧版本号，下一个请求就被拦下。它比"签发时间 + 失效基准时间"可靠——
 * 同一毫秒内的两次签发、以及测试里冻结的时钟，都会让时间比较给出错答案，序号不会。
 *
 * <p>签名的比对必须用 {@link MessageDigest#isEqual}（常量时间），
 * 用 {@code equals} 会因为提前返回而泄漏前缀匹配长度，属于可被逐字节爆破的经典错误。
 */
@Component
public class HmacTokenService implements TokenPort {

    private static final Logger log = LoggerFactory.getLogger(HmacTokenService.class);
    private static final String ALGORITHM = "HmacSHA256";

    /** 4 段：userId / version / expireAt / signature。段数变了就说明格式变了。 */
    private static final int PARTS = 4;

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
    public String issue(long userId, int version) {
        long expireAt = System.currentTimeMillis() + ttlMillis;
        String payload = userId + "." + version + "." + expireAt;
        return payload + "." + sign(payload);
    }

    /**
     * 验签 + 过期判定，返回 token 声明的事实。
     *
     * <p>段数必须严格等于 4：老格式（{@code userId.expireAt.signature}）在这里直接判无效。
     * 不写兼容分支是刻意的——老 token 只在升级那一刻存在，用户下次打开小程序
     * 会静默登录重新拿一张，代价是零；而留一条"3 段也认"的路径，等于永久保留一种
     * 不带版本号、因而永远踢不掉的 token 形态。
     */
    @Override
    public Optional<Claims> verify(String token) {
        if (token == null || token.isBlank()) {
            return Optional.empty();
        }
        String[] parts = token.split("\\.");
        if (parts.length != PARTS) {
            return Optional.empty();
        }
        String payload = parts[0] + "." + parts[1] + "." + parts[2];
        if (!MessageDigest.isEqual(sign(payload).getBytes(StandardCharsets.UTF_8),
                parts[3].getBytes(StandardCharsets.UTF_8))) {
            return Optional.empty();
        }
        try {
            if (Long.parseLong(parts[2]) < System.currentTimeMillis()) {
                return Optional.empty();
            }
            return Optional.of(new Claims(Long.parseLong(parts[0]), Integer.parseInt(parts[1])));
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
