package io.github.lemnum.growth.infrastructure.integration.tencent;

import io.github.lemnum.growth.application.config.RuntimeEnv;
import io.github.lemnum.growth.application.port.AuditPort;
import io.github.lemnum.growth.infrastructure.image.AuditImageShrinker;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * 腾讯云内容审核：文本走 TMS {@code TextModeration}，图片走 IMS {@code ImageModeration}。
 *
 * <p>配置见 {@code app.audit.tencent.*}（{@code AUDIT_PROVIDER=tencent} 时才装配）。
 *
 * <h2>三态怎么映射</h2>
 * <table>
 *   <tr><th>云端 Suggestion</th><th>本系统</th><th>为什么</th></tr>
 *   <tr><td>{@code Pass}</td><td>{@code PASS}</td><td>直译</td></tr>
 *   <tr><td>{@code Block}</td><td>{@code REJECT}</td><td>直译。用户能看到记录并改写重提</td></tr>
 *   <tr><td>{@code Review}</td><td>{@code PENDING}</td><td>见下</td></tr>
 *   <tr><td>未知/空</td><td>{@code PENDING}</td><td>不认识的值不能当成通过</td></tr>
 * </table>
 *
 * <p><b>为什么 Review 不是 PASS 也不是 REJECT</b>：本产品没有人工复审队列，
 * "建议人工复审"落不了地。判 REJECT 是拿模型的边界判断去冤枉用户，而且用户改哪儿都不知道；
 * 判 PASS 则等于把 REJECT 的活也放过去。{@code PENDING} 恰好是它的本意——"还没结论"：
 * 内容保持仅作者可见，落一条 WARN 日志供运营抽样，再由 07 §3.4 的超时任务在 10 分钟后放行。
 *
 * <h2>超过 IMS 体积上限的图先压缩再送审</h2>
 * IMS 只收 Base64 后小于 10MB 的图片（原图约 7.5MB）。原图上限提到 20MB 后，大图直接送审
 * 会被体积挡住，等于"传了原图就没审"。这里遇到超限图先交给 {@link AuditImageShrinker}
 * 缩成 JPEG 再送，审核看的仍是同一张图的内容；压缩失败才回到原行为（PENDING + ERROR）。
 * 小图不经过这一层，原样送审。
 *
 * <h2>失败一律 fail-open（PENDING），这是取舍不是疏忽</h2>
 * 网络超时、5xx、密钥无权、响应解析不了——全部返回 {@code PENDING} 并记 ERROR。
 * 理由与 07 §3.4 一致：家庭私密场景（内容不公开展示、只有家人可见），
 * 宁可放过一条未审内容，也不能让用户的内容因为第三方服务抖动而永久卡住或被无理由驳回。
 * 代价是<b>审核服务静默宕机期间所有内容都等于放行</b>——所以这里的日志级别必须是 ERROR，
 * 让"审核没生效"这件事在监控上看得见。
 */
public class TencentAuditClient implements AuditPort {

    private static final Logger log = LoggerFactory.getLogger(TencentAuditClient.class);

    static final String TEXT_HOST = "tms.tencentcloudapi.com";
    static final String TEXT_SERVICE = "tms";
    static final String TEXT_ACTION = "TextModeration";
    static final String IMAGE_HOST = "ims.tencentcloudapi.com";
    static final String IMAGE_SERVICE = "ims";
    static final String IMAGE_ACTION = "ImageModeration";
    /** 两个接口的版本号恰好都是这个（内容安全平台统一 2020-12-29）。 */
    static final String API_VERSION = "2020-12-29";

    /** TMS 单次上限 10000 字符（Unicode）。留 1000 余量，不贴着红线走。 */
    static final int MAX_TEXT_CHARS = 9000;
    /** IMS 限制的是 Base64 编码后的体积：小于 10MB。 */
    static final int MAX_IMAGE_BASE64_BYTES = 10 * 1024 * 1024;
    /**
     * 压缩后的原始字节上限。Base64 后约为原始字节的 4/3，7.5MB 压完约 10MB，
     * 留 0.4MB 余量，确保一定落在 {@link #MAX_IMAGE_BASE64_BYTES} 以内。
     */
    static final int AUDIT_IMAGE_MAX_RAW_BYTES = 7_500_000;

    private static final String TEXT_REJECT_REASON = "内容未通过审核，请修改后重试";
    private static final String IMAGE_REJECT_REASON = "这张图片不符合要求，请更换一张";

    private final Options options;
    private final TencentCloudApi api;
    private final AuditImageShrinker shrinker;
    private final ObjectMapper mapper = new ObjectMapper();

    @Autowired
    public TencentAuditClient(
            @Value("${app.audit.tencent.secret-id:}") String secretId,
            @Value("${app.audit.tencent.secret-key:}") String secretKey,
            @Value("${app.audit.tencent.region:ap-guangzhou}") String region,
            @Value("${app.audit.tencent.biz-type:}") String bizType,
            @Value("${app.audit.tencent.image-biz-type:}") String imageBizType,
            @Value("${app.audit.tencent.timeout-ms:3000}") long timeoutMs,
            @Value("${app.audit.tencent.image-timeout-ms:5000}") long imageTimeoutMs,
            AuditImageShrinker shrinker) {
        // native 下 @Value 的占位符会在 AOT 阶段被求值并固化成空串（编译期没有密钥），
        // 运行时 env 注入的密钥读不到，会在构造时抛"必须配置 AUDIT_SECRET_ID"。
        // 这里用 System.getenv 兜底：JVM 模式 @Value 有值走原路径，native 模式走 env。
        this(new Options(
                RuntimeEnv.orEnv(secretId, "AUDIT_SECRET_ID"),
                RuntimeEnv.orEnv(secretKey, "AUDIT_SECRET_KEY"),
                RuntimeEnv.orEnv(region, "AUDIT_REGION"),
                RuntimeEnv.orEnv(bizType, "AUDIT_BIZ_TYPE"),
                RuntimeEnv.orEnv(imageBizType, "AUDIT_IMAGE_BIZ_TYPE"),
                Duration.ofMillis(timeoutMs), Duration.ofMillis(imageTimeoutMs)), shrinker);
    }

    TencentAuditClient(Options options) {
        this(options, new TencentCloudApi(options.secretId(), options.secretKey(), options.region()), null);
    }

    TencentAuditClient(Options options, AuditImageShrinker shrinker) {
        this(options, new TencentCloudApi(options.secretId(), options.secretKey(), options.region()), shrinker);
    }

    /** 不传压缩器的旧构造：超限图只能按待审处理，仅测试用。 */
    TencentAuditClient(Options options, TencentCloudApi api) {
        this(options, api, null);
    }

    TencentAuditClient(Options options, TencentCloudApi api, AuditImageShrinker shrinker) {
        // 密钥缺失时**启动就失败**，不留到第一次发日记才暴露。
        // 否则领导体验版一切正常（全部 fail-open 放行），上线后才发现审核从来没生效过
        if (isBlank(options.secretId()) || isBlank(options.secretKey())) {
            throw new IllegalStateException(
                    "AUDIT_PROVIDER=tencent 时必须配置 AUDIT_SECRET_ID 与 AUDIT_SECRET_KEY");
        }
        this.options = options;
        this.api = api;
        this.shrinker = shrinker;
        log.info("内容审核接入腾讯云：region={} textBizType={} imageBizType={} 密钥={}",
                options.region(), orDefault(options.bizType(), "默认策略"),
                orDefault(options.imageBizType(), "默认策略"), mask(options.secretId()));
    }

    /** 审核参数。抽成 record 是为了单测能直接构造，不用起 Spring 容器。 */
    record Options(String secretId, String secretKey, String region, String bizType,
                   String imageBizType, Duration timeout, Duration imageTimeout) {
    }

    // ------------------------------------------------------------------ 文本

    @Override
    public Result judge(String openid, String title, String text) {
        // openid 是微信生态的东西，腾讯云按内容判、不认人：参数收下但不用。
        // 端口统一带它，是因为"审谁发的"迟早要用——微信那边不传直接调不通
        String content = join(title, text);
        if (content.isBlank()) {
            // 只有图片没有文字的日记：文本审核无事可做，直接过（图片另有 judgeImage）
            return Result.pass();
        }
        for (String chunk : chunk(content)) {
            Result result = judgeText(chunk);
            if (result.verdict() != Verdict.PASS) {
                // 任一段命中就短路：后面还有没有违规已经不影响结论，少花几次调用
                return result;
            }
        }
        return Result.pass();
    }

    private Result judgeText(String chunk) {
        ObjectNode body = mapper.createObjectNode();
        body.put("Content", Base64.getEncoder().encodeToString(chunk.getBytes(StandardCharsets.UTF_8)));
        if (!isBlank(options.bizType())) {
            body.put("BizType", options.bizType());
        }
        // 显式指定 TEXT：不传时若账号默认策略被改成 AIGC 识别，返回的是"是否 AI 生成"，
        // 字段名一样但语义完全不同，会静默变成一个永远通过的审核
        body.put("Type", "TEXT");

        String raw;
        try {
            raw = api.call(TEXT_HOST, TEXT_SERVICE, TEXT_ACTION, API_VERSION,
                    body.toString(), options.timeout());
        } catch (RuntimeException ex) {
            log.error("文本审核调用失败，按待审处理（内容仅作者可见）：{}", ex.getMessage(), ex);
            return Result.pending();
        }
        return interpret(raw, "文本", TEXT_REJECT_REASON);
    }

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

    /**
     * 按 {@link #MAX_TEXT_CHARS} 切段。
     *
     * <p>当前调用方限死了标题 60 / 正文 2000，永远只有一段——这里是给端口留的余地：
     * 端口承诺的是"审一条文本"，没承诺多长。切段会漏掉跨段违规（API 的硬限制，
     * 没有更好的办法），所以尽量少切。
     */
    private static List<String> chunk(String content) {
        if (content.length() <= MAX_TEXT_CHARS) {
            return List.of(content);
        }
        List<String> chunks = new ArrayList<>();
        int from = 0;
        while (from < content.length()) {
            int to = Math.min(from + MAX_TEXT_CHARS, content.length());
            // 不要把代理对切成两半：劈开的半个 emoji 会让 base64 后的文本变成非法 UTF-8，
            // 直接被服务端拒成 InvalidParameterValue.ErrTextContentType
            if (to < content.length() && Character.isHighSurrogate(content.charAt(to - 1))) {
                to--;
            }
            chunks.add(content.substring(from, to));
            from = to;
        }
        return chunks;
    }

    // ------------------------------------------------------------------ 图片

    @Override
    public Result judgeImage(byte[] content, String mime, String openid) {
        if (content == null || content.length == 0) {
            // 上传层已经挡过空文件，这里只是不让端口在边界上炸
            return Result.pass();
        }
        String encoded = Base64.getEncoder().encodeToString(content);
        if (encoded.length() >= MAX_IMAGE_BASE64_BYTES) {
            // 超限的图直接送不出去。先把原图压成能装进接口的 JPEG 再送审：
            // 原图上限已提到 20MB，不能传了大图就跳过审核；审核看的仍是这张图的内容
            int originalEncodedLength = encoded.length();
            byte[] shrunk = shrinkForAudit(content, mime);
            if (shrunk == null) {
                // 压缩失败才回到原降级：按待审处理 = 上传放行（见类注释的 fail-open 取舍），
                // 但这是**审核的盲区**，必须 ERROR
                log.error("图片 Base64 后 {} 字节，超过 IMS 上限且压缩失败，无法送审（按待审处理） mime={} size={}",
                        originalEncodedLength, mime, content.length);
                return Result.pending();
            }
            encoded = Base64.getEncoder().encodeToString(shrunk);
            if (encoded.length() >= MAX_IMAGE_BASE64_BYTES) {
                log.error("压缩后图片 Base64 仍有 {} 字节，超过 IMS 上限，无法送审（按待审处理） mime={} size={}",
                        encoded.length(), mime, content.length);
                return Result.pending();
            }
            log.info("图片 Base64 后 {} 字节超过 IMS 上限，压缩为 {} 字节后送审 mime={} size={}",
                    originalEncodedLength, shrunk.length, mime, content.length);
        }

        ObjectNode body = mapper.createObjectNode();
        body.put("FileContent", encoded);
        if (!isBlank(options.imageBizType())) {
            body.put("BizType", options.imageBizType());
        }

        String raw;
        try {
            raw = api.call(IMAGE_HOST, IMAGE_SERVICE, IMAGE_ACTION, API_VERSION,
                    body.toString(), options.imageTimeout());
        } catch (RuntimeException ex) {
            log.error("图片审核调用失败，按通过处理（上传接口没有待审态） mime={}：{}",
                    mime, ex.getMessage(), ex);
            return Result.pending();
        }
        return interpret(raw, "图片", IMAGE_REJECT_REASON);
    }

    /**
     * 超限图送审前的压缩。没有压缩器（测试或旧装配）、压缩失败都返回 {@code null}，
     * 由调用方走原有的「按待审处理」降级；任何异常都不能漏出去把审核请求变成 500。
     */
    private byte[] shrinkForAudit(byte[] content, String mime) {
        if (shrinker == null) {
            return null;
        }
        try {
            return shrinker.shrink(content, mime, AUDIT_IMAGE_MAX_RAW_BYTES).orElse(null);
        } catch (RuntimeException ex) {
            log.warn("审核前压缩图片异常 mime={} size={}", mime, content.length, ex);
            return null;
        }
    }

    // ------------------------------------------------------------------ 解析

    /**
     * 把响应 JSON 翻成三态。
     *
     * <p>业务错误也是 HTTP 200，错误在 {@code Response.Error} 里，所以先看它——
     * 不看就会把"密钥被禁用"当成"审核通过"。
     */
    private Result interpret(String raw, String scope, String rejectReason) {
        JsonNode response;
        try {
            response = mapper.readTree(raw).path("Response");
        } catch (JacksonException ex) {
            log.error("{}审核响应不是合法 JSON，按待审处理：{}", scope, truncate(raw), ex);
            return Result.pending();
        }
        if (response.isMissingNode()) {
            log.error("{}审核响应缺 Response 字段，按待审处理：{}", scope, truncate(raw));
            return Result.pending();
        }

        JsonNode error = response.path("Error");
        if (error.isObject()) {
            String code = error.path("Code").asString("-");
            // 带上可操作提示：这几类错误的表现都是"审核静默失效"，光看 code 猜不出该找谁
            log.error("{}审核接口报错 code={} message={} requestId={}{}", scope, code,
                    error.path("Message").asString("-"),
                    response.path("RequestId").asString("-"), hint(code));
            return Result.pending();
        }

        String suggestion = response.path("Suggestion").asString("");
        String label = response.path("Label").asString("");
        String subLabel = response.path("SubLabel").asString("");
        int score = response.path("Score").asInt(0);
        String requestId = response.path("RequestId").asString("-");

        return switch (suggestion) {
            case "Pass" -> {
                log.debug("{}审核通过 label={} requestId={}", scope, label, requestId);
                yield Result.pass();
            }
            case "Block" -> {
                log.info("{}审核驳回 label={}/{} score={} requestId={}",
                        scope, label, subLabel, score, requestId);
                yield Result.reject(rejectReason);
            }
            case "Review" -> {
                // 没有人工复审队列，只能先扣着（见类注释）
                log.warn("{}审核建议复审，按待审处理（仅作者可见，10 分钟后由超时任务放行） "
                        + "label={}/{} score={} requestId={}", scope, label, subLabel, score, requestId);
                yield Result.pending();
            }
            default -> {
                log.warn("{}审核返回未知 Suggestion={}，按待审处理 requestId={}",
                        scope, suggestion, requestId);
                yield Result.pending();
            }
        };
    }

    /**
     * 把腾讯云的业务错误码翻成"该去干什么"。
     *
     * <p>这四类错误的共同点是**都表现为审核静默失效**：接口 200、内容照常发布、
     * 只有这行日志能看出来。原始 code 对排查没有帮助——`UnauthorizedOperation.Unauthorized`
     * 看着像网络/鉴权问题，实际是"内容安全服务没开通"，改代码改一辈子也不会好。
     */
    static String hint(String code) {
        if (code == null) {
            return "";
        }
        if (code.startsWith("AuthFailure")) {
            return "（密钥无效或无权调用该接口：核对 AUDIT_SECRET_ID / AUDIT_SECRET_KEY，"
                    + "以及子账号是否附加了 QcloudTMSFullAccess / QcloudIMSFullAccess）";
        }
        if (code.startsWith("UnauthorizedOperation.CamNoAuth")) {
            // 与下面那条是两个东西：这里是 CAM 策略没给这个子账号，服务本身可能是开着的，
            // 去控制台买套餐永远解决不了。区分它们的依据是同一个账号调账单接口拿到 CamNoAuth、
            // 调审核接口拿到 Unauthorized —— 后者说明鉴权过了，卡在产品开通
            return "（子账号缺少 CAM 策略：给该子账号附加 QcloudTMSFullAccess / QcloudIMSFullAccess，"
                    + "这不是服务没开通）";
        }
        if (code.startsWith("UnauthorizedOperation")) {
            return "（账号未开通内容安全服务或无有效套餐包：控制台「内容安全」里开通 TMS 与 IMS——"
                    + "该服务是付费的，不买套餐会一直报这个错，与代码无关）";
        }
        if (code.startsWith("RequestLimitExceeded") || code.startsWith("LimitExceeded")) {
            return "（调用超限：需要限频或申请提额；当前调用方是同步调用，没有重试）";
        }
        if (code.startsWith("FailedOperation")) {
            return "（服务端处理失败：多为图片格式/体积不被接受，看 message 里的具体原因）";
        }
        return "";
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

    private static String orDefault(String value, String fallback) {
        return isBlank(value) ? fallback : value;
    }

    /** 密钥只露前 6 位：够在控制台比对是哪把 key，又不至于写进日志就能用。 */
    private static String mask(String secretId) {
        if (secretId == null || secretId.length() <= 6) {
            return "***";
        }
        return secretId.substring(0, 6) + "***";
    }
}
