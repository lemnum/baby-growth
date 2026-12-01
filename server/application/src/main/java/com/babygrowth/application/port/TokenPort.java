package com.babygrowth.application.port;

import java.util.Optional;

/** 登录 token 端口：签发与校验。实现放 infrastructure（HMAC 签名，无状态）。 */
public interface TokenPort {

    String issue(long userId);

    Optional<Long> verify(String token);
}
