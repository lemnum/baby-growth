package com.babygrowth.infrastructure.integration;

import com.babygrowth.application.port.WechatPort;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * 本地的微信登录假实现：不依赖微信服务端，联调与自动化测试才跑得起来。
 *
 * <p>约定 code 形如 {@code mock:openid} 或 {@code mock:openid|unionid}：
 * <ul>
 *   <li>只给 openid → {@code unionid} 为 null，模拟<b>个人主体</b>（拿不到 unionid）</li>
 *   <li>带上 unionid → 用来验证"unionid 补写/比对"那三条分支</li>
 * </ul>
 *
 * <p>生产用 {@code WECHAT_MOCK=false} 关掉，接 {@code jscode2session}。
 */
@Component
@ConditionalOnProperty(value = "app.wechat.mock", havingValue = "true", matchIfMissing = true)
public class MockWechatClient implements WechatPort {

    private static final Logger log = LoggerFactory.getLogger(MockWechatClient.class);

    @Override
    public WechatSession exchange(String code) {
        if (code == null || code.isBlank()) {
            return null;
        }
        log.debug("模拟 code2session：{}", code);
        String value = code.startsWith("mock:") ? code.substring("mock:".length()) : code;
        int separator = value.indexOf('|');
        if (separator < 0) {
            return new WechatSession(value, null);
        }
        String openid = value.substring(0, separator);
        String unionid = value.substring(separator + 1);
        return new WechatSession(openid, unionid.isBlank() ? null : unionid);
    }
}
