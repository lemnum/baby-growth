package io.github.lemnum.growth.application.auth;

import java.util.Set;

/**
 * 一次请求里"这个人能做什么"的快照：角色码集、权限码集、是否超管。
 *
 * <p>为什么不各查一次、而是装成一个对象：一次请求里通常只有一处鉴权，但管理端会出现
 * "先 require 进方法，内部 detail() 再 require 一次"的嵌套。装成对象后，判定只发生在
 * 内存里，库只读一次（见 {@link AccessPolicy}）。
 *
 * <p>{@code isSuper} 与"有没有 ROLE_ADMIN 这个角色码"是两件事：前者来自
 * {@code sys_role.is_super}，是唯一的超管标识；后者只是角色关联，改了角色行就会变。
 * 超管判定只看前者，这样将来给别的角色开某个"全放行"能力时不需要改判定代码。
 *
 * <p>不下发给前端：前端只拿能力位（{@code isAdmin} / {@code canModerate}）。
 * 把码集发出去等于邀请前端"自己判权限"，而前端缓存可篡改。
 */
public record AccessContext(long userId, boolean isSuper,
                            Set<String> roleCodes, Set<String> permCodes) {

    public AccessContext {
        // 防御性拷贝：调用方可能传一个还能改的集合，鉴权快照必须在构造那一刻定死
        roleCodes = roleCodes == null ? Set.of() : Set.copyOf(roleCodes);
        permCodes = permCodes == null ? Set.of() : Set.copyOf(permCodes);
    }

    /** 只查角色，不查权限。仅用于"这个人是不是某个角色"这类业务规则，鉴权请走 {@link AccessPolicy}。 */
    public boolean hasRole(String roleCode) {
        return roleCodes.contains(roleCode);
    }
}
