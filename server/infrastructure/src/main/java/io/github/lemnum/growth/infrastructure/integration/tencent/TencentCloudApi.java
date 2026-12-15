package io.github.lemnum.growth.infrastructure.integration.tencent;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 腾讯云云 API 3.0 的最小客户端：签名 + POST + 拿回原始 JSON 串。
 *
 * <p>只做一件事，不解析业务字段——各接口的字段含义留给调用方，
 * 这样一个类能同时伺候文本审核、图片审核，以后接别的接口也不用改。
 *
 * <p><b>不在事务里调用</b>：这是一次真实 HTTP 往返，SQLite 单写者模型的写锁会横跨整次网络
 * 等待（07 §0.3）。调用方 {@code DiaryService} / {@code FileService} 已经把审核放在事务外。
 */
public class TencentCloudApi {

    private static final Logger log = LoggerFactory.getLogger(TencentCloudApi.class);

    private final HttpClient http;
    private final String secretId;
    private final String secretKey;
    private final String region;

    public TencentCloudApi(String secretId, String secretKey, String region) {
        this.secretId = secretId;
        this.secretKey = secretKey;
        this.region = region;
        this.http = HttpClient.newBuilder()
                // 建连超时与请求超时分开：前者探 DNS/TCP，后者含 TLS 与等响应
                .connectTimeout(Duration.ofSeconds(3))
                .build();
    }

    /**
     * 调一个接口，返回响应 JSON 原文。
     *
     * <p>注意：腾讯云的业务错误<b>也是 HTTP 200</b>，错误放在 {@code Response.Error} 里。
     * 所以"这里没抛异常"不等于"调用成功"，调用方必须自己看 Error 字段——
     * 只看 HTTP 状态码会把"密钥无权"当成"内容通过"。
     *
     * @throws IllegalStateException 网络失败、超时、非 200
     */
    public String call(String host, String service, String action, String version,
                       String payload, Duration timeout) {
        long timestamp = Instant.now().getEpochSecond();
        String authorization = Tc3Signer.authorization(
                secretId, secretKey, host, service, action, payload, timestamp);

        HttpRequest request = HttpRequest.newBuilder(URI.create("https://" + host + "/"))
                .timeout(timeout)
                .header("Content-Type", "application/json; charset=utf-8")
                .header("Authorization", authorization)
                .header("X-TC-Action", action)
                .header("X-TC-Version", version)
                .header("X-TC-Timestamp", Long.toString(timestamp))
                .header("X-TC-Region", region)
                .POST(HttpRequest.BodyPublishers.ofString(payload, StandardCharsets.UTF_8))
                .build();

        long startNanos = System.nanoTime();
        HttpResponse<String> response;
        try {
            response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (IOException ex) {
            throw new IllegalStateException(action + " 调用失败（网络）：" + ex.getMessage(), ex);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(action + " 调用被中断", ex);
        }
        long elapsedMs = (System.nanoTime() - startNanos) / 1_000_000;

        if (response.statusCode() != 200) {
            throw new IllegalStateException(action + " 返回 HTTP " + response.statusCode()
                    + "，耗时 " + elapsedMs + "ms");
        }
        log.debug("{} 完成，耗时 {}ms", action, elapsedMs);
        return response.body();
    }
}
