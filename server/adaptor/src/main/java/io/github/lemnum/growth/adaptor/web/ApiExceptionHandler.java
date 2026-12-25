package io.github.lemnum.growth.adaptor.web;

import io.github.lemnum.growth.application.error.BizException;
import io.github.lemnum.growth.common.domain.shared.DomainException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

/**
 * 异常 → 响应。
 *
 * <p>两条约定：
 * <ul>
 *   <li>业务异常带自己的 HTTP 状态与业务码，前端按段处理；</li>
 *   <li>未预期异常统一 500/9000，<b>只把异常写日志，不把堆栈或 SQL 回给前端</b>——
 *       错误信息里经常带着表名、字段名，等于免费给攻击者画地图。</li>
 * </ul>
 */
@RestControllerAdvice
public class ApiExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);

    /** 与 FileService 的大小校验共用同一个配置：改上限只改一处，两层的 1016 文案不会漂移 */
    private final long maxUploadBytes;

    public ApiExceptionHandler(@Value("${app.file.max-bytes:20971520}") long maxUploadBytes) {
        this.maxUploadBytes = maxUploadBytes;
    }

    @ExceptionHandler(BizException.class)
    public ResponseEntity<ApiResponse<Object>> handleBiz(BizException ex) {
        log.debug("业务异常 {} {} {}", ex.httpStatus(), ex.code(), ex.getMessage());
        return ResponseEntity.status(ex.httpStatus())
                .body(new ApiResponse<>(ex.code(), ex.getMessage(), ex.data()));
    }

    /**
     * 领域层业务异常：common:domain 的规则不感知 HTTP，只给出业务码、文案与语义分类，
     * 在这里统一翻译成对应的 HTTP 状态，响应体形状与 {@link BizException} 完全一致。
     */
    @ExceptionHandler(DomainException.class)
    public ResponseEntity<ApiResponse<Object>> handleDomain(DomainException ex) {
        HttpStatus status = switch (ex.getKind()) {
            case UNAUTHENTICATED -> HttpStatus.UNAUTHORIZED;
            case FORBIDDEN -> HttpStatus.FORBIDDEN;
            case NOT_FOUND -> HttpStatus.NOT_FOUND;
            case CONFLICT -> HttpStatus.CONFLICT;
            case INTERNAL -> HttpStatus.INTERNAL_SERVER_ERROR;
            case VALIDATION -> HttpStatus.BAD_REQUEST;
        };
        log.debug("领域异常 {} {} {}", status.value(), ex.getCode(), ex.getMessage());
        return ResponseEntity.status(status)
                .body(new ApiResponse<>(ex.getCode(), ex.getMessage(), ex.getData()));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<ApiResponse<Void>> handleIllegalArgument(IllegalArgumentException ex) {
        return ResponseEntity.badRequest().body(ApiResponse.error(1000, ex.getMessage()));
    }

    /**
     * 文件超过 multipart 上限。
     *
     * <p>这条必须在 {@link #handleUnexpected} 之前命中：容器在进入 Controller 之前就抛了，
     * 落到兜底会变成 500/9000「服务开小差了」——用户只是选了张大图，看到这句话只会以为 App 坏了。
     * 用同一个 1016 与用例层的大小校验对齐，前端按一种提示处理。
     */
    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<ApiResponse<Void>> handleUploadTooLarge(MaxUploadSizeExceededException ex) {
        log.debug("上传超过 multipart 上限 {}", ex.getMessage());
        long megabytes = Math.max(1, maxUploadBytes / 1024 / 1024);
        return ResponseEntity.badRequest().body(ApiResponse.error(1016, "单张图片不能超过 " + megabytes + "MB"));
    }

    /**
     * multipart 里缺了 {@code file} 这个 part。
     *
     * <p>前端把 {@code name} 写错（比如 {@code image}）时走这里。不映射的话会落到兜底 500，
     * 而真实原因是"字段名不对"，一个 400 能省掉半小时排查。
     */
    @ExceptionHandler(MissingServletRequestPartException.class)
    public ResponseEntity<ApiResponse<Void>> handleMissingPart(MissingServletRequestPartException ex) {
        log.debug("缺少 multipart part {}", ex.getRequestPartName());
        return ResponseEntity.badRequest().body(ApiResponse.error(1000, "没有收到图片文件"));
    }

    /**
     * 缺必填 query 参数。
     *
     * <p>不处理的话会落到兜底 500/9000「服务开小差了」——而这只是调用方少传了一个 childId，
     * 一个 400 能直接说清"缺哪个"。500 会让人去翻服务端日志，最后发现是请求自己的问题。
     */
    @ExceptionHandler(MissingServletRequestParameterException.class)
    public ResponseEntity<ApiResponse<Void>> handleMissingParam(MissingServletRequestParameterException ex) {
        log.debug("缺少请求参数 {}", ex.getParameterName());
        return ResponseEntity.badRequest()
                .body(ApiResponse.error(1000, "缺少必填参数：" + ex.getParameterName()));
    }

    /** 参数类型不对（{@code childId=abc}）。同样是 400，不是 500。 */
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ApiResponse<Void>> handleTypeMismatch(MethodArgumentTypeMismatchException ex) {
        log.debug("参数类型不正确 {}", ex.getName());
        return ResponseEntity.badRequest()
                .body(ApiResponse.error(1000, "参数格式不正确：" + ex.getName()));
    }

    /**
     * 静态资源不存在（{@code /files/xxx.jpg}）。
     *
     * <p>Spring 6.1 起，找不到静态资源抛的是 {@link NoResourceFoundException}，
     * 不映射就会落到兜底 {@link #handleUnexpected}，变成 <b>500 + 一条 ERROR 堆栈</b>。
     * 后果有两层：一是用户看到"服务开小差了"而其实只是图片被删了；
     * 二是扫描器扫 {@code /files/../} 或裂图重试都会刷 ERROR，真故障反而被淹。
     *
     * <p>这类请求本来就是"没有就是没有"，所以回 404 且只记 DEBUG。
     */
    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<ApiResponse<Void>> handleNoResource(NoResourceFoundException ex) {
        log.debug("静态资源不存在 {}", ex.getResourcePath());
        return ResponseEntity.<ApiResponse<Void>>status(HttpStatus.NOT_FOUND).build();
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiResponse<Void>> handleUnexpected(Exception ex) {
        log.error("未预期异常", ex);
        return ResponseEntity.internalServerError().body(ApiResponse.error(9000, "服务开小差了，请稍后重试"));
    }
}