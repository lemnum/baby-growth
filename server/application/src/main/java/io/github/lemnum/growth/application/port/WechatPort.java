package io.github.lemnum.growth.application.port;

/**
 * 微信小程序登录端口：{@code code2session}。
 *
 * <p>必须有假实现——本地联调、自动化测试都不应依赖微信服务端。
 * 生产实现要处理:openid 恒有、unionid 可能为空（个人主体拿不到 unionid，08 §2.2）。
 */
public interface WechatPort {

    /**
     * @param code wx.login 拿到的一次性 code
     * @return 会话信息；code 无效时返回 null
     */
    WechatSession exchange(String code);

    record WechatSession(String openid, String unionid) {
    }
}
