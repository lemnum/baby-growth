package com.babygrowth.infrastructure.integration.wechat;

import com.babygrowth.application.port.WechatPort;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * 小程序静默登录的真实实现：{@code wx.login} 的 code 换 openid。
 *
 * <p>与 {@code MockWechatClient} 互斥：{@code WECHAT_MOCK=true}（默认）用假实现，
 * {@code false} 用本类。两者都缺的后果是上下文直接起不来——这正是第一次上生产时踩到的坑，
 * 当时只有假实现，把 {@code WECHAT_MOCK} 置 false 后报
 * {@code required a bean of type 'WechatPort'}。
 *
 * <h2>为什么用 GET + 查询串</h2>
 * {@code sns/jscode2session} 没有 POST 版本，四个参数全在 URL 上。
 * 这意味着 <b>AppSecret 会出现在 URL 里</b>，所以：
 * <ul>
 *   <li>日志只打 {@code stripQuery} 之后的部分（{@link WechatApi} 已内建）</li>
 *   <li>异常信息里不能带原始 URL</li>
 *   <li>不要给这个方法加 DEBUG 级的全量请求日志</li>
 * </ul>
 *
 * <h2>返回值语义</h2>
 * 端口契约是"code 无效返回 null"，但<b>网络故障不是 code 无效</b>：
 * 网络/超时/非 200 向上抛，让调用方变成可重试的失败；
 * 只有微信明确回了 {@code errcode != 0} 才返回 null。混在一起会让"服务端挂了"
 * 显示成"登录失败，请重试"，用户重试一百次也不会好，而日志里什么都看不出来。
 */
@Component
@ConditionalOnProperty(value = "app.wechat.mock", havingValue = "false")
public class WechatLoginClient implements WechatPort {

    private static final Logger log = LoggerFactory.getLogger(WechatLoginClient.class);

    static final String JSCODE2SESSION_URL = "https://api.weixin.qq.com/sns/jscode2session";

    /**
     * 这两个是配置错误，不是用户操作错误：出现在日志里必须是 ERROR，
     * 否则"全家都登不进去"会被淹没在 WARN 里查半天。
     */
    private static final int ERRCODE_INVALID_APPID = 40013;
    private static final int ERRCODE_INVALID_SECRET = 40125;

    private final Config config;
    private final WechatApi api;
    private final ObjectMapper mapper = new ObjectMapper();

    @Autowired
    public WechatLoginClient(
            @Value("${app.wechat.appid:}") String appid,
            @Value("${app.wechat.secret:}") String secret,
            @Value("${app.wechat.login-timeout-ms:3000}") long timeoutMs) {
        this(new Config(appid, secret, Duration.ofMillis(timeoutMs)));
    }

    WechatLoginClient(Config config) {
        this(config, new WechatApi());
    }

    WechatLoginClient(Config config, WechatApi api) {
        this.config = config;
        this.api = api;
    }

    @Override
    public WechatSession exchange(String code) {
        if (code == null || code.isBlank()) {
            return null;
        }
        if (isBlank(config.appid()) || isBlank(config.secret())) {
            // 不放到构造函数里炸：那会让"先部署、后填密钥"的顺序走不通。
            // 但每次登录都必须喊出来，否则表现只是"所有人都登不进去"
            throw new IllegalStateException(
                    "WECHAT_MOCK=false 时必须配置 WECHAT_APPID 与 WECHAT_SECRET（小程序 AppSecret）");
        }

        String url = JSCODE2SESSION_URL
                + "?appid=" + encode(config.appid())
                + "&secret=" + encode(config.secret())
                + "&js_code=" + encode(code)
                + "&grant_type=authorization_code";

        JsonNode response = parse(api.get(url, config.timeout()));

        int errcode = response.path("errcode").asInt(0);
        if (errcode != 0) {
            String errmsg = response.path("errmsg").asString("-");
            if (errcode == ERRCODE_INVALID_APPID || errcode == ERRCODE_INVALID_SECRET) {
                log.error("微信登录配置有误 errcode={} errmsg={}（检查 WECHAT_APPID / WECHAT_SECRET）",
                        errcode, errmsg);
            } else {
                // 40029 code 无效 / 40163 code 已用过 / 45011 频率限制：都是正常业务波动
                log.warn("code2session 返回错误 errcode={} errmsg={}", errcode, errmsg);
            }
            return null;
        }

        String openid = response.path("openid").asString("");
        if (openid.isBlank()) {
            log.error("code2session 成功但没有 openid，响应结构可能变了");
            return null;
        }
        String unionid = response.path("unionid").asString("");
        // 个人主体拿不到 unionid，这是常态不是异常（08 §2.2）
        return new WechatSession(openid, unionid.isBlank() ? null : unionid);
    }

    private JsonNode parse(String raw) {
        try {
            return mapper.readTree(raw);
        } catch (JacksonException ex) {
            // 不能把 raw 打进日志：里面可能有 session_key
            throw new IllegalStateException("code2session 响应不是合法 JSON", ex);
        }
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    record Config(String appid, String secret, Duration timeout) {
    }
}
