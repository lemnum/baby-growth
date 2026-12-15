package io.github.lemnum.growth.infrastructure.integration.wechat;

import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * 小程序 {@code access_token} 的获取与缓存。
 *
 * <h2>为什么用 stable_token 而不是 cgi-bin/token</h2>
 * 老接口每调一次就<b>让上一个 token 失效</b>：两个实例同时刷新，会互相把对方的 token 顶掉，
 * 表现为"随机出现 40001 invalid credential"，且越并发越频繁。
 * {@code stable_token} 在 {@code force_refresh=false} 时返回同一个有效 token，
 * 多实例各自持有也不会互相踢。这是本产品唯一需要 token 的地方，不值得为它引 Redis，
 * 但"多实例互相顶掉"这个问题必须靠接口选型解决，不能靠加锁——锁只在一个进程里有效。
 *
 * <h2>提前 5 分钟换</h2>
 * token 有效期 7200 秒。贴着过期时间用，会出现"取出时有效、送达时已过期"——
 * 一次网络往返 + 微信侧处理的时间足够跨过边界。提前 5 分钟换掉，代价是每天多一次调用。
 */
public class WechatAccessToken {

    private static final Logger log = LoggerFactory.getLogger(WechatAccessToken.class);

    static final String STABLE_TOKEN_URL = "https://api.weixin.qq.com/cgi-bin/stable_token";
    /** 提前换新的余量：7200 秒里拿出 300 秒，足够一次往返 + 服务端排队。 */
    static final long REFRESH_AHEAD_MS = 5 * 60 * 1000L;

    private final WechatApi api;
    private final String appid;
    private final String secret;
    private final Duration timeout;
    private final ObjectMapper mapper = new ObjectMapper();

    private String token;
    private long expiresAt;

    public WechatAccessToken(WechatApi api, String appid, String secret, Duration timeout) {
        this.api = api;
        this.appid = appid;
        this.secret = secret;
        this.timeout = timeout;
    }

    /** 拿一个可用 token，必要时刷新。 */
    public synchronized String get() {
        long now = System.currentTimeMillis();
        if (token != null && now < expiresAt - REFRESH_AHEAD_MS) {
            return token;
        }
        return refresh();
    }

    /**
     * 作废当前 token（收到 40001 等"token 不可用"错误时调用）。
     *
     * <p>下一个 {@link #get()} 会重新取。作废而不是立刻重取：一个坏 token 往往同时被多个
     * 线程撞上，让它们各自重取会打出几次无谓的请求，下一次 get 时集中刷新一次就够。
     */
    public synchronized void invalidate() {
        this.token = null;
        this.expiresAt = 0;
    }

    private String refresh() {
        ObjectNode body = mapper.createObjectNode();
        body.put("grant_type", "client_credential");
        body.put("appid", appid);
        body.put("secret", secret);
        // force_refresh=false：关键。true 会让别的实例手上的 token 立刻失效
        body.put("force_refresh", false);

        String raw;
        try {
            raw = api.post(STABLE_TOKEN_URL, body.toString(), timeout);
        } catch (RuntimeException ex) {
            throw new IllegalStateException("获取微信 access_token 失败：" + ex.getMessage(), ex);
        }

        JsonNode response;
        try {
            response = mapper.readTree(raw);
        } catch (JacksonException ex) {
            throw new IllegalStateException("微信 access_token 响应不是合法 JSON", ex);
        }

        JsonNode error = response.path("errcode");
        if (error.isNumber() && error.asInt() != 0) {
            // appid/secret 错、IP 白名单未配、接口权限未开都在这里。启动时配错不会暴露，
            // 第一次发日记才会——所以这条日志必须带上 errcode 与 errmsg
            throw new IllegalStateException("获取微信 access_token 被拒 errcode=" + error.asInt()
                    + " errmsg=" + response.path("errmsg").asString("-"));
        }

        String value = response.path("access_token").asString("");
        if (value.isBlank()) {
            throw new IllegalStateException("微信 access_token 响应缺 access_token 字段");
        }
        long expiresIn = response.path("expires_in").asLong(7200L);
        this.token = value;
        this.expiresAt = System.currentTimeMillis() + expiresIn * 1000L;
        log.info("已获取微信 access_token（{} 秒后过期）", expiresIn);
        return value;
    }

    /** 是否已有可用 token。只给测试与日志用。 */
    boolean cached() {
        return token != null && System.currentTimeMillis() < expiresAt - REFRESH_AHEAD_MS;
    }
}
