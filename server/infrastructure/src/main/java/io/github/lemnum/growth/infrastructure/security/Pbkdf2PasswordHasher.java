package io.github.lemnum.growth.infrastructure.security;

import io.github.lemnum.growth.application.port.PasswordHasher;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.security.spec.InvalidKeySpecException;
import java.util.HexFormat;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * PBKDF2-HMAC-SHA256 密码哈希。
 *
 * <p>存储格式：{@code pbkdf2$<迭代次数>$<盐 hex>$<哈希 hex>}。
 * <b>迭代次数写在串里</b>，是为了将来调高成本时老密码还能验通——否则一次调参等于全员改密。
 *
 * <p>为什么不是 MD5/SHA256 直接加盐：GPU 每秒能算百亿次 SHA256，8 位密码几小时就撞完。
 * PBKDF2 把每次尝试的成本抬到几十毫秒，配合登录限流才叫"有成本"。
 *
 * <p>为什么不是 Argon2/bcrypt：都要引第三方库，而构建是离线的。PBKDF2 是 JDK 自带的、
 * OWASP 明确接受的选项，对本项目（家庭内部、几十个账号）绰绰有余。
 */
@Component
public class Pbkdf2PasswordHasher implements PasswordHasher {

    private static final Logger log = LoggerFactory.getLogger(Pbkdf2PasswordHasher.class);

    private static final String ALGORITHM = "PBKDF2WithHmacSHA256";
    private static final String PREFIX = "pbkdf2";
    private static final String SEPARATOR = "$";

    /**
     * OWASP 2023 对 PBKDF2-HMAC-SHA256 的建议是 600000。这里取 210000，是"安全"与
     * "单核小服务器上登录别超过 100ms"的折中；迭代次数写在哈希串里，将来提高不影响老密码。
     */
    private static final int ITERATIONS = 210_000;
    private static final int SALT_BYTES = 16;
    private static final int KEY_BITS = 256;

    private final SecureRandom random = new SecureRandom();

    @Override
    public String hash(String rawPassword) {
        byte[] salt = new byte[SALT_BYTES];
        random.nextBytes(salt);
        byte[] derived = derive(rawPassword, salt, ITERATIONS);
        HexFormat hex = HexFormat.of();
        return PREFIX + SEPARATOR + ITERATIONS + SEPARATOR + hex.formatHex(salt)
                + SEPARATOR + hex.formatHex(derived);
    }

    @Override
    public boolean matches(String rawPassword, String encodedPassword) {
        if (rawPassword == null || encodedPassword == null || encodedPassword.isBlank()) {
            return false;
        }
        String[] parts = encodedPassword.split("\\" + SEPARATOR);
        if (parts.length != 4 || !PREFIX.equals(parts[0])) {
            log.warn("密码哈希格式不认识，按不匹配处理：{}", abbreviate(encodedPassword));
            return false;
        }
        try {
            int iterations = Integer.parseInt(parts[1]);
            byte[] salt = HexFormat.of().parseHex(parts[2]);
            byte[] expected = HexFormat.of().parseHex(parts[3]);
            byte[] actual = derive(rawPassword, salt, iterations);
            // 常量时间比较：用 Arrays.equals 会因提前返回而泄漏"前几个字节对了"
            return MessageDigest.isEqual(expected, actual);
        } catch (RuntimeException ex) {
            log.warn("密码哈希解析失败，按不匹配处理：{}", abbreviate(encodedPassword), ex);
            return false;
        }
    }

    private static byte[] derive(String rawPassword, byte[] salt, int iterations) {
        PBEKeySpec spec = new PBEKeySpec(rawPassword.toCharArray(), salt, iterations, KEY_BITS);
        try {
            return SecretKeyFactory.getInstance(ALGORITHM).generateSecret(spec).getEncoded();
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("JVM 缺少 " + ALGORITHM, ex);
        } catch (InvalidKeySpecException ex) {
            throw new IllegalStateException("PBKDF2 参数非法", ex);
        } finally {
            // 及时清掉 PBEKeySpec 里的字符副本，减少内存中明文密码的存活时间
            spec.clearPassword();
        }
    }

    /** 日志里只留前缀，别把整条哈希打出去——哈希本身也是凭证。 */
    private static String abbreviate(String value) {
        String text = value == null ? "" : value;
        return text.length() <= 16 ? text : text.substring(0, 16) + "...";
    }

    /** 供自检/测试使用：把明文按指定盐派生，验证格式与实现一致。 */
    static byte[] deriveForTest(String rawPassword, byte[] salt, int iterations) {
        return derive(rawPassword, salt, iterations);
    }

    static int iterations() {
        return ITERATIONS;
    }
}
