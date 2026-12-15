package io.github.lemnum.growth.infrastructure.integration.wechat;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 微信服务端接口的最小 HTTP 封装：POST JSON、拿回原始 JSON 串。
 *
 * <p>只做请求，不解析业务字段——微信的返回里错误与成功共用 {@code errcode}，
 * 语义留给调用方（各接口的错误码含义并不一致）。
 *
 * <p><b>与腾讯云那边的区别</b>：腾讯云业务错误是 HTTP 200 + {@code Response.Error}，
 * 微信业务错误同样是 HTTP 200，但错误就在顶层 {@code errcode} 里，没有外层包装。
 */
public class WechatApi {

    private static final Logger log = LoggerFactory.getLogger(WechatApi.class);

    private final HttpClient http;

    public WechatApi() {
        this.http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(3))
                .build();
    }

    /**
     * POST 一个 JSON 到微信接口，返回响应原文。
     *
     * @throws IllegalStateException 网络失败、超时、非 200
     */
    public String post(String url, String body, Duration timeout) {
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .timeout(timeout)
                .header("Content-Type", "application/json; charset=utf-8")
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                .build();
        return execute(request, url);
    }

    /**
     * GET 一个微信接口，返回响应原文。
     *
     * <p>只有 {@code jscode2session} 用：它没有 POST 版本，凭据和 code 全在查询串里。
     * 因此这里的 {@code url} <b>含 secret</b>，日志只能打 {@link #stripQuery(String)} 之后的部分。
     *
     * @throws IllegalStateException 网络失败、超时、非 200
     */
    public String get(String url, Duration timeout) {
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .timeout(timeout)
                .GET()
                .build();
        return execute(request, url);
    }

    private String execute(HttpRequest request, String url) {
        long startNanos = System.nanoTime();
        HttpResponse<String> response;
        try {
            response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (IOException ex) {
            throw new IllegalStateException("微信接口调用失败（网络）：" + ex.getMessage(), ex);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("微信接口调用被中断", ex);
        }
        long elapsedMs = (System.nanoTime() - startNanos) / 1_000_000;

        if (response.statusCode() != 200) {
            throw new IllegalStateException("微信接口返回 HTTP " + response.statusCode()
                    + "，耗时 " + elapsedMs + "ms");
        }
        log.debug("微信接口调用完成，耗时 {}ms url={}", elapsedMs, stripQuery(url));
        return response.body();
    }

    /** 日志里不能带 {@code access_token}——它是可用的凭证，落在日志里等于泄露。 */
    static String stripQuery(String url) {
        int index = url.indexOf('?');
        return index < 0 ? url : url.substring(0, index);
    }
}
