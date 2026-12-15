package io.github.lemnum.growth.adaptor.web;

import io.github.lemnum.growth.application.auth.AccessContext;
import io.github.lemnum.growth.application.auth.AccessContextHolder;
import io.github.lemnum.growth.application.auth.AuthService;
import io.github.lemnum.growth.application.error.BizException;
import io.github.lemnum.growth.application.port.AccessStore;
import io.github.lemnum.growth.application.port.TokenPort;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * 认证拦截：解析 {@code Authorization: Bearer <token>}，把 userId 放进请求属性，
 * 并把当前用户的鉴权快照（角色码 / 权限码 / 超管标识）装进请求上下文。
 *
 * <p>只做 L1 认证（token 有效 + 账号存在 + 未注销 + 会话没被换绑作废）。家庭身份与权限点在用例层校验——
 * 一个人可能同时在多个家庭、角色不同，把它塞进全局会话必然出错（07 §0.2）。
 *
 * <p>第三项（{@code authService.requireActive}）不是多余的查询：token 无状态、撤不回，
 * 账号注销后旧 token 还能用到过期，换绑微信后旧微信上的会话也一样。只有每个请求都验一次
 * {@code status} 与 {@code token_version}，这两种"立即失效"才成立。
 *
 * <p>顺手装快照是刻意的：一次请求里通常有 1–2 处鉴权（方法入口 + 内部 detail()），
 * 装一次就让它们都只读内存。代价是每个请求多三条本地索引查找——比在每个 service 里
 * 各查一遍便宜，也比让每个调用点自己记住"这里要不要缓存"可靠。
 */
@Component
public class AuthInterceptor implements HandlerInterceptor {

    public static final String USER_ID_ATTRIBUTE = "currentUserId";

    private final AuthService authService;
    private final AccessStore accessStore;
    private final AccessContextHolder accessContextHolder;

    public AuthInterceptor(AuthService authService, AccessStore accessStore,
                           AccessContextHolder accessContextHolder) {
        this.authService = authService;
        this.accessStore = accessStore;
        this.accessContextHolder = accessContextHolder;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        String header = request.getHeader("Authorization");
        if (header == null || !header.startsWith("Bearer ")) {
            throw BizException.unauthorized(2001, "未登录或登录已过期");
        }
        TokenPort.Claims claims = authService.authenticate(header.substring("Bearer ".length()).trim())
                .orElseThrow(() -> BizException.unauthorized(2001, "未登录或登录已过期"));
        authService.requireActive(claims);
        AccessContext context = accessStore.load(claims.userId());
        accessContextHolder.attach(context);
        request.setAttribute(USER_ID_ATTRIBUTE, claims.userId());
        return true;
    }
}
