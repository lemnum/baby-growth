package com.babygrowth.adaptor.web;

import com.babygrowth.application.auth.AuthService;
import com.babygrowth.application.error.BizException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * 认证拦截：解析 {@code Authorization: Bearer <token>}，把 userId 放进请求属性。
 *
 * <p>只做 L1 认证（token 有效 + 账号存在）。家庭身份与权限点在用例层校验——
 * 一个人可能同时在多个家庭、角色不同，把它塞进全局会话必然出错（07 §0.2）。
 */
@Component
public class AuthInterceptor implements HandlerInterceptor {

    public static final String USER_ID_ATTRIBUTE = "currentUserId";

    private final AuthService authService;

    public AuthInterceptor(AuthService authService) {
        this.authService = authService;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        String header = request.getHeader("Authorization");
        if (header == null || !header.startsWith("Bearer ")) {
            throw BizException.unauthorized(2001, "未登录或登录已过期");
        }
        long userId = authService.authenticate(header.substring("Bearer ".length()).trim())
                .orElseThrow(() -> BizException.unauthorized(2001, "未登录或登录已过期"));
        authService.me(userId);
        request.setAttribute(USER_ID_ATTRIBUTE, userId);
        return true;
    }
}
