package io.github.lemnum.growth.application.port;

import io.github.lemnum.growth.application.auth.AccessContext;

/**
 * 系统级鉴权数据的出站端口：一次取回某用户的角色码、权限码与超管标识。
 *
 * <p>与 {@link AuthStore#hasRole} 的区别不是风格，是语义：{@code hasRole} 只能回答
 * "有没有某个角色"，而系统权限点（{@code sys_role_permission}）在它那里是完全不可见的。
 * 统一鉴权要同时回答两件事，所以单开一个端口，而不是给 {@code hasRole} 加参数。
 */
public interface AccessStore {

    /**
     * 装一次快照。用户不存在或没有任何角色时返回 {@code isSuper=false} + 两个空集，
     * <b>不抛异常</b>：认证层已经保证 userId 有效，这里的空集自然会导到 403，不需要另一条错误路径。
     */
    AccessContext load(long userId);
}
