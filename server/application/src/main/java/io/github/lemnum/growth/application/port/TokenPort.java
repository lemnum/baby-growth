package io.github.lemnum.growth.application.port;

import java.util.Optional;

/**
 * 登录 token 端口：签发与校验。实现放 infrastructure（HMAC 签名，无状态）。
 *
 * <p><b>为什么 payload 里要带版本号</b>：无状态 token 的通病是"撤不回"。
 * 注销能靠每次请求查一次 {@code status} 兜住，但换绑微信没有对应的状态位——
 * 旧微信上的会话与账号状态完全一致，只有"这张 token 是换绑之前签的"这一点不同。
 * 把 {@code sys_user.token_version} 签进 payload，再把 {@code +1} 写进库，
 * 新旧 token 就自然分开了：不需要会话表，也不需要黑名单。
 */
public interface TokenPort {

    /**
     * 一张已验签的 token 所声明的事实。
     *
     * @param userId  签发对象
     * @param version 签发时的会话版本号；与库里现值不一致即视为已作废
     */
    record Claims(long userId, int version) {
    }

    String issue(long userId, int version);

    Optional<Claims> verify(String token);
}
