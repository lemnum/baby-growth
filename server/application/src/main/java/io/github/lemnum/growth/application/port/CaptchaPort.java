package io.github.lemnum.growth.application.port;

/**
 * 图形/滑块验证端口。
 *
 * <p>这一层不是可选的：图形验证如果只在前端画个图、后端不验，攻击者直接打接口，
 * 一夜能烧掉几百块短信费（07 §1.3）。
 */
public interface CaptchaPort {

    /** 签发一次性凭证（真实现返回图片，假实现直接把答案写在响应里）。 */
    String issue();

    /** 消费：成功返回 true 并作废该凭证；重复使用返回 false。 */
    boolean consume(String token);
}
