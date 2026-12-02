package com.babygrowth.infrastructure.integration.wechat;

import com.babygrowth.application.port.AuditPort;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * 微信小程序内容安全：文本走 {@code security.msgSecCheck}（v2）。
 *
 * <p>免费、无需购买套餐，是 UGC 小程序提审的合格实现。配置见 {@code app.audit.wechat.*}
 * 与 {@code app.wechat.appid/secret}（{@code AUDIT_PROVIDER=wechat} 时才装配）。
 *
 * <h2>三态怎么映射</h2>
 * <table>
 *   <tr><th>{@code result.suggest}</th><th>本系统</th><th>说明</th></tr>
 *   <tr><td>{@code pass}</td><td>{@code PASS}</td><td>直译</td></tr>
 *   <tr><td>{@code risky}</td><td>{@code REJECT}</td><td>直译，用户可改写重提</td></tr>
 *   <tr><td>{@code review}</td><td>{@code PENDING}</td><td>没有人工复审队列，见类注释末尾</td></tr>
 * </table>
 *
 * <h2>为什么必须带 openid</h2>
 * 官方要求 {@code openid} 必填，且"用户需在近两小时访问过小程序"。它的作用不是标识用户，
 * 而是让微信用这个人的历史行为做风控——同一条文本，长期正常用户与新注册号的阈值不同。
 * 所以取不到 openid 时只能落 {@code PENDING}：<b>不能当通过</b>。把"调不通"翻译成"通过"
 * 等于审核从来没生效，而这在业务层看起来完全正常（发布 200、内容可见）。
 *
 * <h2>图片：本实现没有接入，这是已知缺口，不是遗漏</h2>
 * 微信的图片审核只有异步接口 {@code mediaCheckAsync}，并且：
 * <ol>
 *   <li>它<strong>只接受公网可下载的 {@code media_url}</strong>，检测服务器没有小程序的登录态；</li>
 *   <li>结果不返回给调用方，而是<b>30 分钟内推送到"消息推送"配置的回调地址</b>。</li>
 * </ol>
 * 这两条与"先审后存"直接冲突：上传时文件还没落库、没有 id、更没有一个公网 URL。
 * 旧版同步接口 {@code imgSecCheck} 已被官方下线（社区 2025-10 答复"已不可用"，
 * 文档页 404），没有可替代的同步方案。
 *
 * <p>因此 {@link #judgeImage} 一律返回 {@code PENDING}（上传按通过放行），并在第一条
 * 记一条 ERROR。<b>这意味着图片实际上没有被检测</b>——要补齐需要：公网可访问的
 * {@code media_url}、{@code file_asset} 上的审核状态列、消息推送回调接口与超时兜底。
 * 补法写在 {@code docs/dev/audit.md} §8.4。想一次到位就用 {@code AUDIT_PROVIDER=tencent}
 * （同步、按量付费）。
 *
 * <h2>失败一律 fail-open</h2>
 * 网络超时、非 200、{@code errcode != 0}、响应解析不了 → {@code PENDING} + ERROR。
 * 理由与 07 §3.4 一致。代价是接口故障期间全部放行，所以这几条日志必须是 ERROR 级。
 */
@Component
@ConditionalOnProperty(value = "app.audit.provider", havingValue = "wechat")
public class WechatAuditClient implements AuditPort {

    private static final Logger log = LoggerFactory.getLogger(WechatAuditClient.class);

    static final String TEXT_URL = "https://api.weixin.qq.com/wxa/msg_sec_check";
    /** 官方 v2 上限 2500 字。正文限 2000，当前永远是单段；切段是给端口留的余地。 */
    static final int MAX_TEXT_CHARS = 2500;

    private static final String TEXT_REJECT_REASON = "内容未通过审核，请修改后重试";

    /** 「图片没审」这个事实只播报一次：每张图都 ERROR 会把这个严重问题淹在噪声里。 */
    private final AtomicBoolean imageGapLogged = new AtomicBoolean();

    private final Config config;
    private final WechatApi api;
    private final WechatAccessToken token;
    private final ObjectMapper mapper = new ObjectMapper();

    @Autowired
    public WechatAuditClient(
            @Value("${app.wechat.appid:}") String appid,
            @Value("${app.wechat.secret:}") String secret,
            @Value("${app.audit.wechat.scene:4}") int scene,
            @Value("${app.audit.wechat.timeout-ms:3000}") long timeoutMs) {
        this(new Config(appid, secret, scene, Duration.ofMillis(timeoutMs)));
    }

    WechatAuditClient(Config config) {
        this(config, new WechatApi());
    }

    WechatAuditClient(Config config, WechatApi api) {
        // 配错就在启动时炸掉，不留到第一次发日记：否则体验版一切"正常"（全部 fail-open）
        if (isBlank(config.appid()) || isBlank(config.secret())) {
            throw new IllegalStateException(
                    "AUDIT_PROVIDER=wechat 时必须配置 WECHAT_APPID 与 WECHAT_SECRET（小程序 AppSecret）");
        }
        this.config = config;
        this.api = api;
        this.token = new WechatAccessToken(api, config.appid(), config.secret(), config.timeout());
        log.info("内容审核接入微信 msgSecCheck：appid={} scene={}（图片审核未接入，上传按待审放行）",
                config.appid(), config.scene());
    }

    /** 审核参数。抽成 record 是为了单测能直接构造，不用起 Spring 容器。 */
    record Config(String appid, String secret, int scene, Duration timeout) {
    }

    // ------------------------------------------------------------------ 文本

    @Override
    public Result judge(String openid, String title, String text) {
        String content = join(title, text);
        if (content.isBlank()) {
            // 只有图片没有文字：文本审核无事可做（图片那条是本实现的已知缺口）
            return Result.pass();
        }
        if (isBlank(openid)) {
            log.error("缺少 openid，微信文本审核无法调用（官方要求 openid 必填），"
                    + "按待审处理：内容仅作者可见，10 分钟后由超时任务放行");
            return Result.pending();
        }
        for (String chunk : chunk(content)) {
            Result result = judgeChunk(openid, chunk);
            if (result.verdict() != Verdict.PASS) {
                // 任一段命中就短路：后面有没有违规已经不影响结论，也少花一次免费额度
                return result;
            }
        }
        return Result.pass();
    }

    private Result judgeChunk(String openid, String chunk) {
        ObjectNode body = mapper.createObjectNode();
        body.put("openid", openid);
        body.put("scene", config.scene());
        // version 必须显式传 2：不传时行为随历史版本漂移，而 1.0 的口径与 2.0 不同
        body.put("version", 2);
        body.put("content", chunk);

        JsonNode response;
        try {
            response = call(token.get(), body.toString());
        } catch (RuntimeException ex) {
            log.error("文本审核调用失败，按待审处理（内容仅作者可见）：{}", ex.getMessage(), ex);
            return Result.pending();
        }

        // token 失效与内容无关，换一个重试是安全的。这类错误在 token 被别处顶掉时必然出现
        if (isTokenInvalid(response)) {
            log.warn("微信 access_token 已失效（errcode={}），重取后重试一次",
                    response.path("errcode").asInt());
            token.invalidate();
            try {
                response = call(token.get(), body.toString());
            } catch (RuntimeException ex) {
                log.error("重取 token 后文本审核仍失败，按待审处理：{}", ex.getMessage(), ex);
                return Result.pending();
            }
        }
        return interpret(response);
    }

    private JsonNode call(String accessToken, String payload) {
        String raw = api.post(TEXT_URL + "?access_token=" + accessToken, payload, config.timeout());
        try {
            return mapper.readTree(raw);
        } catch (JacksonException ex) {
            throw new IllegalStateException("微信文本审核响应不是合法 JSON：" + truncate(raw), ex);
        }
    }

    /**
     * 把 {@code result.suggest} 翻成三态。
     *
     * <p>{@code review} 落 {@code PENDING}：本产品没有人工复审队列，"建议复审"落不了地。
     * 判驳回是拿模型边界冤枉用户，判通过等于把该拦的放了；待审才是它"还没结论"的本意
     * ——仅作者可见 + WARN + 到期由 07 §3.4 放行。
     */
    private Result interpret(JsonNode response) {
        int errcode = response.path("errcode").asInt(0);
        if (errcode != 0) {
            log.error("文本审核接口报错 errcode={} errmsg={}{}", errcode,
                    response.path("errmsg").asString("-"), hint(errcode));
            return Result.pending();
        }
        String suggest = response.path("result").path("suggest").asString("");
        int label = response.path("result").path("label").asInt(0);
        String traceId = response.path("trace_id").asString("-");

        return switch (suggest) {
            case "pass" -> {
                log.debug("文本审核通过 label={} traceId={}", label, traceId);
                yield Result.pass();
            }
            case "risky" -> {
                log.info("文本审核驳回 label={} traceId={}", label, traceId);
                yield Result.reject(TEXT_REJECT_REASON);
            }
            case "review" -> {
                log.warn("文本审核建议复审，按待审处理（仅作者可见） label={} traceId={}",
                        label, traceId);
                yield Result.pending();
            }
            default -> {
                // 不认识的值不能当通过：微信加一档新建议时，静默放行是最坏的默认
                log.warn("文本审核返回未知 suggest={}，按待审处理 traceId={}", suggest, traceId);
                yield Result.pending();
            }
        };
    }

    private static boolean isTokenInvalid(JsonNode response) {
        int errcode = response.path("errcode").asInt(0);
        // 40001 无效凭证 / 42001 过期 / 40014 不合法 / 42007 被别处刷新
        return errcode == 40001 || errcode == 42001 || errcode == 40014 || errcode == 42007;
    }

    /**
     * 错误码 → 该去干什么。
     *
     * <p>这些错误的表现都一样：接口 200、内容照常发布、审核静默失效。原始 errcode 对排查
     * 没有帮助——{@code 40003} 看着像鉴权问题，实际是 openid 与 appid 不配套。
     */
    static String hint(int errcode) {
        return switch (errcode) {
            case 40013, 40125 -> "（appid 或 AppSecret 不对：核对 WECHAT_APPID / WECHAT_SECRET）";
            case 40003 -> "（openid 不合法：通常是它与 appid 不配套，或用户近期没进过小程序）";
            case 40129 -> "（scene 超出 1–4 的取值）";
            case 45009, 45011 -> "（调用超限：未上架的小程序只有 100 次/天，上线后 4000 次/分）";
            case -1 -> "（微信侧系统繁忙，稍后重试）";
            default -> "";
        };
    }

    // ------------------------------------------------------------------ 图片

    @Override
    public Result judgeImage(byte[] content, String mime, String openid) {
        if (content == null || content.length == 0) {
            // 上传层已经挡过空文件，这里只是不让端口在边界上炸
            return Result.pass();
        }
        if (imageGapLogged.compareAndSet(false, true)) {
            log.error("图片审核未接入：微信只提供异步的 mediaCheckAsync，需要公网可下载的 media_url "
                    + "与消息推送回调，见 docs/dev/audit.md §8.4。当前按待审放行"
                    + "——图片实际未被检测，上架前必须补上");
        } else {
            log.debug("图片审核未接入，按待审放行 mime={} size={}", mime, content.length);
        }
        return Result.pending();
    }

    // ------------------------------------------------------------------ 工具

    /** 标题与正文拼成一段送审：分开审会漏掉"标题起头 + 正文接上"这类跨段表达。 */
    private static String join(String title, String text) {
        String t = title == null ? "" : title.strip();
        String c = text == null ? "" : text.strip();
        if (t.isEmpty()) {
            return c;
        }
        if (c.isEmpty()) {
            return t;
        }
        return t + "\n" + c;
    }

    /** 按 {@link #MAX_TEXT_CHARS} 切段。切段会漏跨段违规，所以尽量少切。 */
    private static List<String> chunk(String content) {
        if (content.length() <= MAX_TEXT_CHARS) {
            return List.of(content);
        }
        List<String> chunks = new ArrayList<>();
        int from = 0;
        while (from < content.length()) {
            int to = Math.min(from + MAX_TEXT_CHARS, content.length());
            // 不把代理对切成两半：半个 emoji 会让 JSON 里的字符串变成非法 UTF-8
            if (to < content.length() && Character.isHighSurrogate(content.charAt(to - 1))) {
                to--;
            }
            chunks.add(content.substring(from, to));
            from = to;
        }
        return chunks;
    }

    private static String truncate(String raw) {
        if (raw == null) {
            return "null";
        }
        return raw.length() <= 200 ? raw : raw.substring(0, 200) + "...";
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
