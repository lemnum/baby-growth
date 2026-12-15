package io.github.lemnum.growth.application.error;

/**
 * 业务异常：带 HTTP 状态码 + 业务码，由 adaptor 的错误处理器翻译成 {@code {code,message}}。
 *
 * <p>业务码分段的约定见 07 §0.5：1xxx 参数、2xxx 未登录、3xxx 无权、4xxx 不存在、
 * 5xxx 状态冲突、6xxx 频控、9xxx 服务异常。前端按段决定交互方式，不按具体码。
 */
public class BizException extends RuntimeException {

    private final int httpStatus;
    private final int code;

    /**
     * 附加数据：极少数字段需要它。为 {@code null} 时响应里的 {@code data} 也是 {@code null}，
     * 与既有行为完全一致。
     *
     * <p><b>为什么不是所有错误都带</b>：能让前端少发一次请求的只有两类——
     * 一类是"这个冲突具体是什么"（接种表的 {@code 409/5021}，要列出已有分组才能弹窗），
     * 另一类是"你要我先做的是哪一步"（顺序约束的 {@code 400/1057}，要指出缺第几剂）。
     * 其余错误的 {@code message} 已经说完了，加 {@code data} 只是多一个没人读的字段。
     */
    private final Object data;

    public BizException(int httpStatus, int code, String message) {
        this(httpStatus, code, message, null);
    }

    public BizException(int httpStatus, int code, String message, Object data) {
        super(message);
        this.httpStatus = httpStatus;
        this.code = code;
        this.data = data;
    }

    public int httpStatus() {
        return httpStatus;
    }

    public int code() {
        return code;
    }

    public Object data() {
        return data;
    }

    /** 400/1xxx 参数错误。 */
    public static BizException badRequest(int code, String message) {
        return new BizException(400, code, message);
    }

    /**
     * 400/1xxx 参数错误，且要让前端知道"缺的是哪一步"。
     *
     * <p>顺序约束（{@code 1057}）用它：文案只说"请先记录第 1 剂"，而前端要能直接打开
     * 那一剂的记录弹层，就得知道它的 {@code itemId}。让前端自己去同组行里找，
     * 等于把"哪一针算缺"这条规则抄了第二份。
     */
    public static BizException badRequest(int code, String message, Object data) {
        return new BizException(400, code, message, data);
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

    /**
     * 409/5xxx，且是"看起来像拒绝、其实只是提醒"的那一类。
     *
     * <p>接种表重复添加（{@code 5021}）用它：必须能被同一个请求解决——
     * 带 {@code confirm=true} 重发就成功。前端拿到的冲突清单只用于弹窗文案，
     * 不用于自己判断"要不要拦"。
     */
    public static BizException conflict(int code, String message, Object data) {
        return new BizException(409, code, message, data);
    }

    /** 429/6xxx 频控。 */
    public static BizException tooManyRequests(int code, String message) {
        return new BizException(429, code, message);
    }
}
