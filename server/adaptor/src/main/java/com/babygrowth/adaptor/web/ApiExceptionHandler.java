package com.babygrowth.adaptor.web;

import com.babygrowth.application.error.BizException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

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

    @ExceptionHandler(BizException.class)
    public ResponseEntity<ApiResponse<Void>> handleBiz(BizException ex) {
        log.debug("业务异常 {} {} {}", ex.httpStatus(), ex.code(), ex.getMessage());
        return ResponseEntity.status(ex.httpStatus())
                .body(ApiResponse.error(ex.code(), ex.getMessage()));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<ApiResponse<Void>> handleIllegalArgument(IllegalArgumentException ex) {
        return ResponseEntity.badRequest().body(ApiResponse.error(1000, ex.getMessage()));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiResponse<Void>> handleUnexpected(Exception ex) {
        log.error("未预期异常", ex);
        return ResponseEntity.internalServerError().body(ApiResponse.error(9000, "服务开小差了，请稍后重试"));
    }
}
