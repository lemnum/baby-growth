package io.github.lemnum.growth.adaptor.web;

import io.github.lemnum.growth.application.auth.AccessContext;
import io.github.lemnum.growth.application.auth.AccessContextHolder;
import java.util.Optional;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;

/**
 * 用请求属性承载鉴权快照。
 *
 * <p>为什么不用 {@code ThreadLocal}：请求属性由容器在请求结束时整份丢弃，
 * 不存在"线程被复用后还留着上一个人的快照"这种事故（异步审核线程尤其危险）。
 *
 * <p>取不到请求上下文时（定时任务、异步线程、单测里直接调用例）返回空，
 * 由 {@code AccessPolicy} 回落到现查——同一个请求里不会出现"半份快照"。
 */
@Component
public class RequestAccessContextHolder implements AccessContextHolder {

    private static final String ATTRIBUTE = RequestAccessContextHolder.class.getName() + ".context";

    /**
     * 直接读当前线程绑定的请求：拦截器刚 set 完，紧接着的用例代码在同一个线程里跑，
     * 这条路径比把 request 一路往下传干净得多。
     */
    @Override
    public Optional<AccessContext> current() {
        RequestAttributes attrs = RequestContextHolder.getRequestAttributes();
        if (attrs == null) {
            return Optional.empty();
        }
        Object value = attrs.getAttribute(ATTRIBUTE, RequestAttributes.SCOPE_REQUEST);
        return value instanceof AccessContext ctx ? Optional.of(ctx) : Optional.empty();
    }

    @Override
    public void attach(AccessContext context) {
        RequestAttributes attrs = RequestContextHolder.getRequestAttributes();
        if (attrs == null) {
            // 没有请求可挂：调用方拿到的是"没装载"，用例层会现查一次，行为仍然正确
            return;
        }
        attrs.setAttribute(ATTRIBUTE, context, RequestAttributes.SCOPE_REQUEST);
    }
}
