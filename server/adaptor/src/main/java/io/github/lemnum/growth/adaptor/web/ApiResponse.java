package io.github.lemnum.growth.adaptor.web;

/**
 * 统一响应：{@code {code, message, data}}。
 *
 * <p>HTTP 状态码只表达大类（400/401/403/404/409/429/500），业务细分看 {@code code}，
 * 前端按 code 的千位段决定交互方式，不按具体码硬编码（07 §0.5）。
 */
public record ApiResponse<T>(int code, String message, T data) {

    public static <T> ApiResponse<T> ok(T data) {
        return new ApiResponse<>(0, "ok", data);
    }

    public static ApiResponse<Void> ok() {
        return new ApiResponse<>(0, "ok", null);
    }

    public static ApiResponse<Void> error(int code, String message) {
        return new ApiResponse<>(code, message, null);
    }
}
