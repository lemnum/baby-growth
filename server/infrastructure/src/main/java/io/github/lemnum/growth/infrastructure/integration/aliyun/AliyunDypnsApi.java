package io.github.lemnum.growth.infrastructure.integration.aliyun;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * 阿里云号码认证服务（Dypnsapi）的 RPC 风格最小客户端：公共参数 + HMAC-SHA1 签名 + POST 表单。
 *
 * <p><b>为什么手写而不是引官方 SDK</b>：跟 {@code Tc3Signer} 一样的取舍——只需要一个
 * {@code SendSmsVerifyCode} 接口，引一整套 SDK 带进来的传递依赖和 Jackson 版本冲突
 * 比这 100 行麻烦。RPC 签名是稳定契约（Version 2017-05-25 沿用了多年）。
 *
 * <p><b>三个最容易签错的坑</b>（都是 RPC 规范的硬要求，不是实现细节）：
 * <ol>
 *   <li>参数要按<b>字典序</b>排序，且 Value 先 URL 编码一遍、拼接后的整个 query 再编码一遍
 *       ——双层编码，少一层就报 {@code SignatureNotMatch}；</li>
 *   <li>{@code percentEncode} 必须用 RFC3986：空格是 {@code %20} 不是 {@code +}，
 *       且 {@code *} 要编码成 {@code %2A}。{@code URLEncoder} 的默认行为两条都不满足；</li>
 *   <li>参与签名的 key 是 {@code AccessKeySecret + "&"}，末尾这个 & 是规范的一部分，
 *       漏掉会签名失败但报错信息看不出来。</li>
 * </ol>
 *
 * <p><b>业务错误也是 HTTP 200</b>：错误在响应 JSON 的 {@code Code} 字段里。
 * 这里只负责把原始 JSON 解析成 {@link Result}，具体错误码的可操作提示由调用方给。
 */
public class AliyunDypnsApi {

    private static final Logger log = LoggerFactory.getLogger(AliyunDypnsApi.class);

    static final String ENDPOINT = "dypnsapi.aliyuncs.com";
    static final String API_VERSION = "2017-05-25";
    static final String SIGNATURE_METHOD = "HMAC-SHA1";
    static final String SIGNATURE_VERSION = "1.0";

    private final HttpClient http;
    private final String accessKeyId;
    private final String accessKeySecret;
    private final String endpoint;
    private final ObjectMapper mapper = new ObjectMapper();

    public AliyunDypnsApi(String accessKeyId, String accessKeySecret) {
        this(accessKeyId, accessKeySecret, ENDPOINT);
    }

    AliyunDypnsApi(String accessKeyId, String accessKeySecret, String endpoint) {
        this(accessKeyId, accessKeySecret, endpoint, HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(3))
                .build());
    }

    AliyunDypnsApi(String accessKeyId, String accessKeySecret, String endpoint, HttpClient http) {
        this.accessKeyId = accessKeyId;
        this.accessKeySecret = accessKeySecret;
        this.endpoint = endpoint;
        this.http = http;
    }

    /** 解析后的响应。不抛异常——调用方按 Code 决定怎么处理。 */
    record Result(boolean success, String code, String message, String requestId) {
    }

    /**
     * 发送短信验证码。验证码由调用方给出（本项目的 AuthService 自己生成、自己校验），
     * 阿里云只负责送达——见 {@code AliyunSmsSender} 的类注释。
     */
    public Result sendSmsVerifyCode(String phone, String signName, String templateCode,
                                    String templateParam, int validSeconds, Duration timeout) {
        Map<String, String> params = new LinkedHashMap<>();
        params.put("Action", "SendSmsVerifyCode");
        params.put("Format", "JSON");
        params.put("Version", API_VERSION);
        params.put("SignatureMethod", SIGNATURE_METHOD);
        params.put("SignatureVersion", SIGNATURE_VERSION);
        params.put("SignatureNonce", java.util.UUID.randomUUID().toString());
        params.put("Timestamp", java.time.Instant.now()
                .truncatedTo(java.time.temporal.ChronoUnit.SECONDS)
                .toString());
        params.put("AccessKeyId", accessKeyId);
        params.put("PhoneNumber", phone);
        params.put("SignName", signName);
        params.put("TemplateCode", templateCode);
        params.put("TemplateParam", templateParam);
        params.put("ValidTime", Integer.toString(validSeconds));

        String canonical = canonicalQuery(params);
        String stringToSign = "POST&" + percentEncode("/") + "&" + percentEncode(canonical);
        String signature = hmacSha1Base64(accessKeySecret + "&", stringToSign);

        String body = canonical + "&Signature=" + percentEncode(signature);
        HttpRequest request = HttpRequest.newBuilder(URI.create("https://" + endpoint + "/"))
                .timeout(timeout)
                .header("Content-Type", "application/x-www-form-urlencoded; charset=utf-8")
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                .build();

        long startNanos = System.nanoTime();
        HttpResponse<String> response;
        try {
            response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (IOException ex) {
            throw new IllegalStateException("SendSmsVerifyCode 调用失败（网络）：" + ex.getMessage(), ex);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("SendSmsVerifyCode 调用被中断", ex);
        }
        long elapsedMs = (System.nanoTime() - startNanos) / 1_000_000;

        if (response.statusCode() != 200) {
            throw new IllegalStateException("SendSmsVerifyCode 返回 HTTP " + response.statusCode()
                    + "，耗时 " + elapsedMs + "ms");
        }
        log.debug("SendSmsVerifyCode 完成，耗时 {}ms", elapsedMs);
        return parse(response.body());
    }

    /** 按 key 字典序拼 canonical query。签名和请求体用的是同一串。 */
    static String canonicalQuery(Map<String, String> params) {
        Map<String, String> sorted = new TreeMap<>(params);
        return sorted.entrySet().stream()
                .map(e -> percentEncode(e.getKey()) + "=" + percentEncode(e.getValue()))
                .collect(Collectors.joining("&"));
    }

    /**
     * RFC3986 编码。{@code URLEncoder} 的默认行为是 application/x-www-form-urlencoded：
     * 空格给 {@code +}、{@code *} 不编码、{@code ~} 编成 {@code %7E}——三条都与 RPC 签名要求相反。
     */
    static String percentEncode(String value) {
        StringBuilder out = new StringBuilder(value.length());
        for (byte b : value.getBytes(StandardCharsets.UTF_8)) {
            int c = b & 0xFF;
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9') || c == '-' || c == '_' || c == '.' || c == '~') {
                out.append((char) c);
            } else {
                out.append('%').append(String.format("%02X", c));
            }
        }
        return out.toString();
    }

    static String hmacSha1Base64(String key, String data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA1");
            mac.init(new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), "HmacSHA1"));
            return Base64.getEncoder().encodeToString(mac.doFinal(data.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException | java.security.InvalidKeyException ex) {
            throw new IllegalStateException("HMAC-SHA1 不可用", ex);
        }
    }

    Result parse(String raw) {
        JsonNode root;
        try {
            root = mapper.readTree(raw);
        } catch (tools.jackson.core.JacksonException ex) {
            throw new IllegalStateException("SendSmsVerifyCode 响应不是合法 JSON：" + truncate(raw), ex);
        }
        String code = root.path("Code").asString("");
        String message = root.path("Message").asString("");
        // 成功响应把 RequestId 放在 Model 下，错误响应才放在顶层——两处都取。
        String requestId = root.path("Model").path("RequestId").asString("");
        if (requestId.isEmpty()) {
            requestId = root.path("RequestId").asString("");
        }
        boolean success = "OK".equalsIgnoreCase(code) && root.path("Success").asBoolean(false);
        return new Result(success, code, message, requestId);
    }

    private static String truncate(String raw) {
        return raw == null ? "null" : raw.length() <= 200 ? raw : raw.substring(0, 200) + "...";
    }
}
