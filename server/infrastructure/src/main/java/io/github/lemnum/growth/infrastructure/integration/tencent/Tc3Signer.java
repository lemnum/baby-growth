package io.github.lemnum.growth.infrastructure.integration.tencent;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.HexFormat;
import java.util.Locale;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * 腾讯云 API 3.0 的 TC3-HMAC-SHA256 签名。
 *
 * <p>没有引官方 SDK：一个 10MB 的 jar（还带 okhttp）换这 60 行，对只需要两个接口的
 * 项目不划算，而且签名算法是稳定契约，几年没变过。算法见官方「签名方法 v3」。
 *
 * <p><b>两个必须记住的坑</b>（都是官方文档明写的）：
 * <ol>
 *   <li>派生密钥用的日期必须是 <b>UTC+0</b> 的那一天。用本地时区的话，东八区在
 *       凌晨 0–8 点算出来的日期会多一天，表现为"白天能调通、凌晨必定签名错误"</li>
 *   <li>时间戳与服务器时间相差超过 5 分钟会被拒（{@code AuthFailure.SignatureExpire}）</li>
 * </ol>
 *
 * <p>{@code host} 参与签名但<b>不要自己设 Host 头</b>：JDK 的 HttpClient 把 Host 列为
 * 禁止设置的受限头，实际发出去的值由 URI 决定。只要 URI 的 host 与这里传的一致，
 * 签名就对得上——传两个不同的值才会 401。
 */
final class Tc3Signer {

    private static final String ALGORITHM = "TC3-HMAC-SHA256";
    private static final String SERVICE_CONTENT_TYPE = "application/json; charset=utf-8";
    /** 参与签名的头，必须按字典序小写，且与实际发出的头一一对应。 */
    private static final String SIGNED_HEADERS = "content-type;host;x-tc-action";
    private static final DateTimeFormatter UTC_DATE =
            DateTimeFormatter.ofPattern("yyyy-MM-dd").withZone(ZoneOffset.UTC);

    private Tc3Signer() {
    }

    /**
     * 生成 {@code Authorization} 头的值。
     *
     * @param timestamp 秒级时间戳，同时要放进 {@code X-TC-Timestamp} 头
     */
    static String authorization(String secretId, String secretKey, String host, String service,
                                String action, String payload, long timestamp) {
        String canonicalRequest = canonicalRequest(host, action, payload);
        String scope = scope(service, timestamp);
        String stringToSign = ALGORITHM + "\n"
                + timestamp + "\n"
                + scope + "\n"
                + sha256Hex(canonicalRequest);

        byte[] secretDate = hmac(("TC3" + secretKey).getBytes(StandardCharsets.UTF_8), utcDate(timestamp));
        byte[] secretService = hmac(secretDate, service);
        byte[] secretSigning = hmac(secretService, "tc3_request");
        String signature = HexFormat.of().formatHex(hmac(secretSigning, stringToSign));

        return ALGORITHM + " Credential=" + secretId + "/" + scope
                + ", SignedHeaders=" + SIGNED_HEADERS
                + ", Signature=" + signature;
    }

    /**
     * 规范请求串。抽出来是为了能用官方的示例向量逐行比对——
     * 签名错的时候，90% 错在这一段的空行与大小写上，而不是 HMAC 本身。
     */
    static String canonicalRequest(String host, String action, String payload) {
        return "POST\n"
                + "/\n"
                // POST 请求的 query string 固定为空（官方注明）
                + "\n"
                + "content-type:" + SERVICE_CONTENT_TYPE + "\n"
                + "host:" + host + "\n"
                + "x-tc-action:" + action.toLowerCase(Locale.ROOT) + "\n"
                + "\n"
                + SIGNED_HEADERS + "\n"
                + sha256Hex(payload);
    }

    /** 凭证作用域：{@code 日期/服务/tc3_request}。 */
    static String scope(String service, long timestamp) {
        return utcDate(timestamp) + "/" + service + "/tc3_request";
    }

    static String utcDate(long timestamp) {
        return UTC_DATE.format(Instant.ofEpochSecond(timestamp));
    }

    static String sha256Hex(String text) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            // SHA-256 是 JDK 必须提供的算法，走不到这里
            throw new IllegalStateException("JVM 缺少 SHA-256", ex);
        }
    }

    private static byte[] hmac(byte[] key, String data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return mac.doFinal(data.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException | java.security.InvalidKeyException ex) {
            throw new IllegalStateException("HMAC-SHA256 不可用", ex);
        }
    }
}
