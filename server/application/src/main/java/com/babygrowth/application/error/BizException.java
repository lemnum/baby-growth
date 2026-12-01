package com.babygrowth.application.error;

/**
 * 业务异常：带 HTTP 状态码 + 业务码，由 adaptor 的错误处理器翻译成 {@code {code,message}}。
 *
 * <p>业务码分段的约定见 07 §0.5：1xxx 参数、2xxx 未登录、3xxx 无权、4xxx 不存在、
 * 5xxx 状态冲突、6xxx 频控、9xxx 服务异常。前端按段决定交互方式，不按具体码。
 */
public class BizException extends RuntimeException {

    private final int httpStatus;
    private final int code;

    public BizException(int httpStatus, int code, String message) {
        super(message);
        this.httpStatus = httpStatus;
        this.code = code;
    }

    public int httpStatus() {
        return httpStatus;
    }

    public int code() {
        return code;
    }

    /** 400/1xxx 参数错误。 */
    public static BizException badRequest(int code, String message) {
        return new BizException(400, code, message);
    }

    /** 401/2xxx 未登录或凭证过期。 */
    public static BizException unauthorized(int code, String message) {
        return new BizException(401, code, message);
    }

    /** 403/3xxx 已登录但无权。前端不弹 toast，按"按钮不渲染"处理。 */
    public static BizException forbidden(int code, String message) {
        return new BizException(403, code, message);
    }

    /**
     * 404/4xxx 资源不存在。
     *
     * <p>无权限访问某个家庭时也返回 404 而不是 403：403 等于告诉攻击者"这个家庭存在"，
     * 配合 ID 遍历就能枚举全站家庭（07 §2.2）。
     */
    public static BizException notFound(int code, String message) {
        return new BizException(404, code, message);
    }

    /** 409/5xxx 状态冲突（验证码已用、已点赞等）。 */
    public static BizException conflict(int code, String message) {
        return new BizException(409, code, message);
    }

    /** 429/6xxx 频控。 */
    public static BizException tooManyRequests(int code, String message) {
        return new BizException(429, code, message);
    }
}
