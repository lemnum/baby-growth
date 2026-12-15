package io.github.lemnum.growth.adaptor.web;

import io.github.lemnum.growth.application.notification.ClientContext;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * 全局解析三个 {@code X-Client-*} header，装成 {@link ClientContext} 放进请求属性。
 *
 * <p><b>为什么不用 HandlerInterceptor</b>：拦截器只覆盖 {@code /api/**} 且排在鉴权之后，
 * 而客户端上下文是传输层的东西——登录/换票接口（还没有 token）也要带，静态资源除外。
 * Filter 是无差别的一层，正中"全局通用"的语义。
 *
 * <p>解析结果只用于路由 / 统计 / 兼容性，<b>不参与鉴权</b>（header 可伪造）。
 * 缺 header 走 fallback；枚举外的值告警后走 fallback，不拒绝请求。
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class ClientContextFilter extends OncePerRequestFilter {

    public static final String ATTRIBUTE = "clientContext";

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        String platformRaw = request.getHeader("X-Client-Platform");
        String envRaw = request.getHeader("X-Client-Env");
        String versionRaw = request.getHeader("X-Client-Version");
        ClientContext context;
        if (platformRaw == null && envRaw == null) {
            context = ClientContext.fallback();
        } else {
            ClientContext.ClientPlatform platform = ClientContext.ClientPlatform.parse(platformRaw);
            ClientContext.AppEnv env = ClientContext.AppEnv.parse(envRaw);
            if (platform == null || env == null) {
                context = ClientContext.fallback();
            } else {
                String version = versionRaw == null || versionRaw.length() > 32
                        ? null : versionRaw;
                context = new ClientContext(platform, env, version);
            }
        }
        request.setAttribute(ATTRIBUTE, context);
        chain.doFilter(request, response);
    }
}
