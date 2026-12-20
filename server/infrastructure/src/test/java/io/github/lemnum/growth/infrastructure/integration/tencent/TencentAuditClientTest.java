package io.github.lemnum.growth.infrastructure.integration.tencent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.lemnum.growth.application.port.AuditPort;
import io.github.lemnum.growth.application.port.AuditPort.Verdict;
import io.github.lemnum.growth.infrastructure.image.AuditImageShrinker;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * 腾讯云审核客户端的映射与降级逻辑。
 *
 * <p>全部离线：把 HTTP 那一层换成桩，只验证"拿到的 JSON 怎么翻译成三态"。
 * 真正联网的那部分没有自动化测试——它需要真密钥和真计费，属于上线前的冒烟清单，
 * 不是每次提交都要跑的东西。签名则由 {@link Tc3SignerTest} 用官方向量钉死。
 */
class TencentAuditClientTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    private static TencentAuditClient.Options options() {
        return new TencentAuditClient.Options("AKIDtest", "secret", "ap-guangzhou",
                "biz_text", "biz_image", Duration.ofSeconds(3), Duration.ofSeconds(5));
    }

    private static TencentAuditClient client(TencentAuditClient.Options options, StubApi api) {
        return new TencentAuditClient(options, api);
    }

    // ------------------------------------------------------------------ 文本三态

    @Test
    @DisplayName("Pass → 通过")
    void passMapsToPass() {
        StubApi api = new StubApi(suggestion("Pass", "Normal", 0));
        assertThat(client(options(), api).judge(null, "今天", "宝宝第一次走路").verdict())
                .isEqualTo(Verdict.PASS);
    }

    @Test
    @DisplayName("Block → 驳回，并给出能展示给用户的理由")
    void blockMapsToReject() {
        StubApi api = new StubApi(suggestion("Block", "Porn", 92));
        AuditPort.Result result = client(options(), api).judge(null, "标题", "正文");
        assertThat(result.verdict()).isEqualTo(Verdict.REJECT);
        assertThat(result.reason()).isNotBlank();
    }

    @Test
    @DisplayName("Review → 待审：没有人工复审队列，不能当通过也不能当驳回")
    void reviewMapsToPending() {
        StubApi api = new StubApi(suggestion("Review", "Terror", 63));
        assertThat(client(options(), api).judge(null, "标题", "正文").verdict())
                .isEqualTo(Verdict.PENDING);
    }

    @Test
    @DisplayName("未知 Suggestion → 待审，而不是通过")
    void unknownSuggestionIsPending() {
        StubApi api = new StubApi(suggestion("Whatever", "Normal", 0));
        assertThat(client(options(), api).judge(null, "标题", "正文").verdict())
                .isEqualTo(Verdict.PENDING);
    }

    // ------------------------------------------------------------------ 失败降级

    @Test
    @DisplayName("业务错误（HTTP 200 + Response.Error）→ 待审，不能当成通过")
    void apiErrorIsPending() {
        StubApi api = new StubApi("""
                {"Response":{"Error":{"Code":"AuthFailure.SecretIdNotFound",
                "Message":"secret id not found"},"RequestId":"req-1"}}""");
        assertThat(client(options(), api).judge(null, "标题", "正文").verdict())
                .isEqualTo(Verdict.PENDING);
    }

    @Test
    @DisplayName("响应不是 JSON → 待审")
    void malformedResponseIsPending() {
        StubApi api = new StubApi("<html>502 Bad Gateway</html>");
        assertThat(client(options(), api).judge(null, "标题", "正文").verdict())
                .isEqualTo(Verdict.PENDING);
    }

    @Test
    @DisplayName("网络异常 → 待审")
    void networkFailureIsPending() {
        StubApi api = new StubApi(null);
        api.failure = new IllegalStateException("connect timed out");
        assertThat(client(options(), api).judge(null, "标题", "正文").verdict())
                .isEqualTo(Verdict.PENDING);
    }

    @Test
    @DisplayName("只有图片没有文字 → 直接通过，不浪费一次调用")
    void blankTextSkipsCall() {
        StubApi api = new StubApi(suggestion("Block", "Porn", 99));
        assertThat(client(options(), api).judge(null, null, "   ").verdict()).isEqualTo(Verdict.PASS);
        assertThat(api.payloads).isEmpty();
    }

    // ------------------------------------------------------------------ 请求内容

    @Test
    @DisplayName("标题与正文拼成一段送审，Content 是 UTF-8 的 Base64")
    void sendsTitleAndTextAsOneChunk() throws Exception {
        StubApi api = new StubApi(suggestion("Pass", "Normal", 0));
        client(options(), api).judge(null, "第一次走路", "扶着沙发站起来了");

        assertThat(api.actions).containsExactly(TencentAuditClient.TEXT_ACTION);
        JsonNode body = JSON.readTree(api.payloads.get(0));
        assertThat(decode(body.path("Content").asString())).isEqualTo("第一次走路\n扶着沙发站起来了");
        assertThat(body.path("BizType").asString()).isEqualTo("biz_text");
        // 显式 TEXT：不传的话账号默认策略若改成 AIGC 识别，会静默变成"永远通过"
        assertThat(body.path("Type").asString()).isEqualTo("TEXT");
    }

    @Test
    @DisplayName("没配策略编号就不传 BizType，用服务端默认策略")
    void omitsBlankBizType() throws Exception {
        StubApi api = new StubApi(suggestion("Pass", "Normal", 0));
        TencentAuditClient.Options noBizType = new TencentAuditClient.Options("AKIDtest", "secret",
                "ap-guangzhou", "  ", null, Duration.ofSeconds(3), Duration.ofSeconds(5));
        client(noBizType, api).judge(null, "标题", "正文");

        assertThat(JSON.readTree(api.payloads.get(0)).has("BizType")).isFalse();
    }

    @Test
    @DisplayName("超过 9000 字符切段送审，任一段驳回就短路")
    void longTextIsChunkedAndShortCircuits() {
        StubApi api = new StubApi(suggestion("Pass", "Normal", 0));
        client(options(), api).judge(null, null, "a".repeat(20_000));

        // 20000 = 9000 + 9000 + 2000
        assertThat(api.payloads).hasSize(3);

        StubApi rejectSecond = new StubApi(suggestion("Pass", "Normal", 0));
        rejectSecond.responses = List.of(
                suggestion("Pass", "Normal", 0),
                suggestion("Block", "Illegal", 88));
        assertThat(client(options(), rejectSecond).judge(null, null, "a".repeat(20_000)).verdict())
                .isEqualTo(Verdict.REJECT);
        assertThat(rejectSecond.payloads).hasSize(2);
    }

    @Test
    @DisplayName("切段不能把 emoji 的代理对劈成两半")
    void chunkNeverSplitsSurrogatePair() {
        StubApi api = new StubApi(suggestion("Pass", "Normal", 0));
        String text = "a".repeat(8_999) + "😀" + "b".repeat(100);
        client(options(), api).judge(null, null, text);

        StringBuilder rebuilt = new StringBuilder();
        for (String payload : api.payloads) {
            String chunk = decode(readTree(payload).path("Content").asString());
            assertThat(Character.isHighSurrogate(chunk.charAt(chunk.length() - 1)))
                    .as("切段不能以半个代理对结尾")
                    .isFalse();
            rebuilt.append(chunk);
        }
        assertThat(rebuilt.toString()).isEqualTo(text);
    }

    // ------------------------------------------------------------------ 图片

    @Test
    @DisplayName("图片走 IMS，FileContent 是原图 Base64")
    void imageUsesIms() throws Exception {
        StubApi api = new StubApi(suggestion("Pass", "Normal", 0));
        byte[] image = {(byte) 0xFF, (byte) 0xD8, 1, 2, 3};

        assertThat(client(options(), api).judgeImage(image, "image/jpeg", null).verdict())
                .isEqualTo(Verdict.PASS);

        assertThat(api.hosts).containsExactly(TencentAuditClient.IMAGE_HOST);
        assertThat(api.actions).containsExactly(TencentAuditClient.IMAGE_ACTION);
        JsonNode body = JSON.readTree(api.payloads.get(0));
        assertThat(Base64.getDecoder().decode(body.path("FileContent").asString())).isEqualTo(image);
        assertThat(body.path("BizType").asString()).isEqualTo("biz_image");
    }

    @Test
    @DisplayName("图片 Block → 驳回，理由是给用户看的换图提示")
    void imageBlockMapsToReject() {
        StubApi api = new StubApi(suggestion("Block", "Porn", 97));
        AuditPort.Result result = client(options(), api).judgeImage(new byte[]{1, 2, 3}, "image/png", null);
        assertThat(result.verdict()).isEqualTo(Verdict.REJECT);
        assertThat(result.reason()).contains("图片");
    }

    @Test
    @DisplayName("Base64 超过 10MB 送不出去 → 待审（上传放行），且不发起调用")
    void oversizedImageIsPendingWithoutCall() {
        StubApi api = new StubApi(suggestion("Block", "Porn", 99));
        // 8,000,000 字节 → Base64 约 10.67MB，超 IMS 的 10MB 上限
        byte[] huge = new byte[8_000_000];

        assertThat(client(options(), api).judgeImage(huge, "image/jpeg", null).verdict())
                .isEqualTo(Verdict.PENDING);
        assertThat(api.payloads).isEmpty();
    }

    @Test
    @DisplayName("超限图先压缩再送审：送出去的是压缩后的 JPEG，压缩上限对齐 IMS 体积")
    void oversizedImageIsShrunkBeforeAudit() throws Exception {
        StubApi api = new StubApi(suggestion("Pass", "Normal", 0));
        byte[] huge = new byte[8_000_000];
        byte[] shrunk = {(byte) 0xFF, (byte) 0xD8, 9, 9, 9};
        List<Integer> limits = new ArrayList<>();
        AuditImageShrinker shrinker = (content, mime, maxBytes) -> {
            limits.add(maxBytes);
            return Optional.of(shrunk);
        };

        assertThat(new TencentAuditClient(options(), api, shrinker)
                .judgeImage(huge, "image/jpeg", null).verdict())
                .isEqualTo(Verdict.PASS);

        assertThat(limits).containsExactly(TencentAuditClient.AUDIT_IMAGE_MAX_RAW_BYTES);
        assertThat(api.payloads).hasSize(1);
        JsonNode body = JSON.readTree(api.payloads.get(0));
        assertThat(Base64.getDecoder().decode(body.path("FileContent").asString())).isEqualTo(shrunk);
    }

    @Test
    @DisplayName("超限图压缩失败 → 待审且不发起调用（与原降级一致）")
    void oversizedImagePendingWhenShrinkFails() {
        StubApi api = new StubApi(suggestion("Block", "Porn", 99));
        AuditImageShrinker shrinker = (content, mime, maxBytes) -> Optional.empty();

        assertThat(new TencentAuditClient(options(), api, shrinker)
                .judgeImage(new byte[8_000_000], "image/jpeg", null).verdict())
                .isEqualTo(Verdict.PENDING);
        assertThat(api.payloads).isEmpty();
    }

    @Test
    @DisplayName("没超限的图原样送审，不经过压缩器")
    void normalImageSkipsShrinker() {
        StubApi api = new StubApi(suggestion("Pass", "Normal", 0));
        List<Boolean> called = new ArrayList<>();
        AuditImageShrinker shrinker = (content, mime, maxBytes) -> {
            called.add(true);
            return Optional.of(new byte[]{1});
        };
        byte[] image = {(byte) 0xFF, (byte) 0xD8, 1, 2, 3};

        assertThat(new TencentAuditClient(options(), api, shrinker)
                .judgeImage(image, "image/jpeg", null).verdict())
                .isEqualTo(Verdict.PASS);
        assertThat(called).isEmpty();
    }

    // ------------------------------------------------------------------ 启动校验

    @Test
    @DisplayName("切到 tencent 却没配密钥 → 启动即失败，不留到第一次发日记")
    void missingCredentialsFailsFast() {
        TencentAuditClient.Options noSecret = new TencentAuditClient.Options("", "",
                "ap-guangzhou", null, null, Duration.ofSeconds(3), Duration.ofSeconds(5));

        assertThatThrownBy(() -> new TencentAuditClient(noSecret))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("AUDIT_SECRET_ID");
    }

    // ------------------------------------------------------------------ 错误提示

    @Test
    @DisplayName("鉴权类错误码给出可操作提示：「未开通服务」不能让人以为是网络问题")
    void authErrorsCarryActionableHint() {
        // 这两类错误的线上表现完全一样：接口 200、内容照常发布、审核静默失效。
        // 唯一的区别在这行日志里，所以映射必须准
        assertThat(TencentAuditClient.hint("UnauthorizedOperation.Unauthorized"))
                .contains("未开通内容安全服务");
        // CamNoAuth 与 Unauthorized 长得像、修法完全不同：前者补策略，后者买套餐。
        // 混成一句"去开通服务"会让运维在控制台白找半天
        assertThat(TencentAuditClient.hint("UnauthorizedOperation.CamNoAuth"))
                .contains("CAM 策略").doesNotContain("未开通内容安全服务");
        assertThat(TencentAuditClient.hint("AuthFailure.SignatureFailure"))
                .contains("AUDIT_SECRET_ID");
        assertThat(TencentAuditClient.hint("RequestLimitExceeded"))
                .contains("限频");
        assertThat(TencentAuditClient.hint("FailedOperation.ImageDecodeFailed"))
                .contains("图片");
        // 不认识的错误码不加戏：硬编一句"常见原因"比没有提示更误导
        assertThat(TencentAuditClient.hint("SomethingBrandNew")).isEmpty();
        assertThat(TencentAuditClient.hint(null)).isEmpty();
    }

    // ------------------------------------------------------------------ 桩

    /** 只替换 HTTP 那一层的桩：记录发了什么，返回预设 JSON。 */
    private static final class StubApi extends TencentCloudApi {

        private final List<String> payloads = new ArrayList<>();
        private final List<String> actions = new ArrayList<>();
        private final List<String> hosts = new ArrayList<>();
        private List<String> responses = List.of();
        private RuntimeException failure;

        StubApi(String response) {
            super("AKIDtest", "secret", "ap-guangzhou");
            this.responses = response == null ? List.of() : List.of(response);
        }

        @Override
        public String call(String host, String service, String action, String version,
                           String payload, Duration timeout) {
            hosts.add(host);
            actions.add(action);
            payloads.add(payload);
            if (failure != null) {
                throw failure;
            }
            int index = Math.min(payloads.size() - 1, responses.size() - 1);
            return responses.isEmpty() ? "" : responses.get(index);
        }
    }

    private static String suggestion(String value, String label, int score) {
        return "{\"Response\":{\"Suggestion\":\"" + value + "\",\"Label\":\"" + label
                + "\",\"SubLabel\":\"\",\"Score\":" + score + ",\"RequestId\":\"req-1\"}}";
    }

    private static JsonNode readTree(String payload) {
        try {
            return JSON.readTree(payload);
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static String decode(String base64) {
        return new String(Base64.getDecoder().decode(base64), StandardCharsets.UTF_8);
    }
}
