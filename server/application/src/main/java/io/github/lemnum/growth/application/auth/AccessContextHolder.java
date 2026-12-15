package io.github.lemnum.growth.application.auth;

import java.util.Optional;

/**
 * "当前请求已经装载的鉴权快照"的持有者。
 *
 * <p>存在的唯一理由是省掉重复查库：{@code AuthInterceptor} 认证通过后装一次，
 * 用例层判定时直接读；读不到（异步线程、测试里直接调用例）就回落到 {@link AccessStore} 现查。
 *
 * <p>由 adaptor 用请求属性实现——application 层不引 Web，不碰 {@code HttpServletRequest}。
 * 请求结束属性随请求一起消失，没有需要手动清理的线程变量。
 */
public interface AccessContextHolder {

    Optional<AccessContext> current();

    /** 装载到当前请求。没有请求上下文（异步线程）时静默忽略。 */
    void attach(AccessContext context);
}
