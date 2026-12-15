package io.github.lemnum.growth.infrastructure.integration.wechat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.lemnum.growth.application.port.AuditPort;
import io.github.lemnum.growth.application.port.AuditPort.Verdict;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * 微信 {@code msgSecCheck} 的映射、切段、token 生命周期。
 *
 * <p>全部打桩，不请求微信。真实调用还需要 AppSecret，见
 * {@code docs/dev/audit.md} §8。
 */
class WechatAuditClientTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    private static final String OPENID = "oTestOpenid1234567890";

    // ------------------------------------------------------------------ 三态映射

    @Test
    @DisplayName("suggest=pass → 通过")
    void passIsPass() {
        StubApi api = new StubApi().text(textOk("pass", 100));

        assertThat(client(api).judge(OPENID, "今天", "宝宝第一次走路").verdict())
                .isEqualTo(Verdict.PASS);
    }

    @Test
    @DisplayName("suggest=risky → 驳回，理由能直接展示给用户")
    void riskyIsReject() {
        AuditPort.Result result = client(new StubApi().text(textOk("risky", 20002)))
                .judge(OPENID, "标题", "正文");

        assertThat(result.verdict()).isEqualTo(Verdict.REJECT);
        assertThat(result.reason()).contains("修改后重试");
    }

    @Test
    @DisplayName("suggest=review → 待审：没有人工复审队列，既不能当通过也不该驳回")
    void reviewIsPending() {
        assertThat(client(new StubApi().text(textOk("review", 21000)))
                .judge(OPENID, "标题", "正文").verdict()).isEqualTo(Verdict.PENDING);
    }

    @Test
    @DisplayName("未知 suggest → 待审，不能当通过")
    void unknownSuggestIsPending() {
        // 微信哪天加一档新建议，静默放行是最坏的默认
        assertThat(client(new StubApi().text(textOk("blocked", 0)))
                .judge(OPENID, "标题", "正文").verdict()).isEqualTo(Verdict.PENDING);
    }

    @Test
    @DisplayName("errcode 非 0 → 待审，不能当成通过")
    void businessErrorIsPending() {
        StubApi api = new StubApi().text("{\"errcode\":40003,\"errmsg\":\"invalid openid\"}");

        assertThat(client(api).judge(OPENID, "标题", "正文").verdict())
                .isEqualTo(Verdict.PENDING);
    }

    @Test
    @DisplayName("网络异常 → 待审")
    void networkFailureIsPending() {
        StubApi api = new StubApi().text(textOk("pass", 100));
        api.failure = new IllegalStateException("连接超时");

        assertThat(client(api).judge(OPENID, "标题", "正文").verdict())
                .isEqualTo(Verdict.PENDING);
    }

    @Test
    @DisplayName("缺 openid → 待审，且不发起调用")
    void missingOpenidIsPendingWithoutCalling() {
        StubApi api = new StubApi().text(textOk("pass", 100));

        // 微信的 openid 是必填项。取不到时不能"跳过审核直接过"，
        // 也不能白跑一次注定失败的请求（40003）
        assertThat(client(api).judge(null, "标题", "正文").verdict()).isEqualTo(Verdict.PENDING);
        assertThat(client(api).judge("  ", "标题", "正文").verdict()).isEqualTo(Verdict.PENDING);
        assertThat(api.textCalls()).isEmpty();
    }

    @Test
    @DisplayName("只有图片没有文字 → 直接通过，不浪费一次免费额度")
    void blankContentPassesWithoutCalling() {
        StubApi api = new StubApi();

        assertThat(client(api).judge(OPENID, null, "   ").verdict()).isEqualTo(Verdict.PASS);
        assertThat(api.textCalls()).isEmpty();
    }

    // ------------------------------------------------------------------ 请求形状

    @Test
    @DisplayName("送审的是明文而不是 Base64，并带上 openid / scene / version=2")
    void requestShapeMatchesV2() {
        StubApi api = new StubApi().text(textOk("pass", 100));

        client(api).judge(OPENID, "第一次走路", "扶着沙发站起来了");

        // 这一点与腾讯云正好相反：TMS 收 Base64，微信收明文。照着上一个实现抄必挂
        JsonNode body = JSON.readTree(api.textCalls().get(0));
        assertThat(body.path("content").asString()).isEqualTo("第一次走路\n扶着沙发站起来了");
        assertThat(body.path("openid").asString()).isEqualTo(OPENID);
        assertThat(body.path("scene").asInt()).isEqualTo(4);
        assertThat(body.path("version").asInt()).isEqualTo(2);
    }

    @Test
    @DisplayName("url 里带 access_token，且是 stable_token 换来的那个")
    void textCallUsesAccessToken() {
        StubApi api = new StubApi().text(textOk("pass", 100));

        client(api).judge(OPENID, "标题", "正文");

        assertThat(api.urls.get(0)).isEqualTo(WechatAccessToken.STABLE_TOKEN_URL);
        assertThat(api.urls.get(1)).isEqualTo(WechatAuditClient.TEXT_URL + "?access_token=TOKEN-1");
        // force_refresh=false 是关键：true 会把别的实例手上的 token 顶掉
        assertThat(JSON.readTree(api.payloads.get(0)).path("force_refresh").asBoolean()).isFalse();
    }

    // ------------------------------------------------------------------ token 生命周期

    @Test
    @DisplayName("token 有缓存：连续两次审核只换一次 token")
    void tokenIsCached() {
        StubApi api = new StubApi().text(textOk("pass", 100));
        WechatAuditClient client = client(api);

        client.judge(OPENID, "标题一", "正文");
        client.judge(OPENID, "标题二", "正文");

        assertThat(api.urls.stream().filter(WechatAccessToken.STABLE_TOKEN_URL::equals).count())
                .isEqualTo(1);
        assertThat(api.textCalls()).hasSize(2);
    }

    @Test
    @DisplayName("token 失效（40001）→ 重取并重试一次，最终按正常结果返回")
    void invalidTokenIsRefreshedAndRetried() {
        StubApi api = new StubApi()
                // 第一次换到 TOKEN-1（会被服务端判失效），重取拿到 TOKEN-2
                .token(tokenOk("TOKEN-1"))
                .token(tokenOk("TOKEN-2"))
                .text("{\"errcode\":40001,\"errmsg\":\"invalid credential\"}")
                .text(textOk("pass", 100));

        assertThat(client(api).judge(OPENID, "标题", "正文").verdict()).isEqualTo(Verdict.PASS);
        // 第一次用 TOKEN-1 撞 40001，之后重取拿到 TOKEN-2 并重试
        assertThat(api.urls.get(1)).endsWith("access_token=TOKEN-1");
        assertThat(api.urls.get(3)).endsWith("access_token=TOKEN-2");
    }

    @Test
    @DisplayName("重取 token 后被拒（appid 错）→ 待审而不是通过")
    void tokenEndpointRejectedIsPending() {
        StubApi api = new StubApi()
                .token("{\"errcode\":40013,\"errmsg\":\"invalid appid\"}");

        assertThat(client(api).judge(OPENID, "标题", "正文").verdict()).isEqualTo(Verdict.PENDING);
        assertThat(api.textCalls()).isEmpty();
    }

    // ------------------------------------------------------------------ 切段

    @Test
    @DisplayName("超过 2500 字切段送审，任一段驳回就短路")
    void longTextIsChunkedAndShortCircuits() {
        StubApi api = new StubApi()
                .text(textOk("pass", 100))
                .text(textOk("risky", 20002))
                .text(textOk("pass", 100));

        AuditPort.Result result = client(api).judge(OPENID, null, "a".repeat(6000));

        assertThat(result.verdict()).isEqualTo(Verdict.REJECT);
        assertThat(api.textCalls()).as("第二段命中后不该再发第三段").hasSize(2);
        assertThat(JSON.readTree(api.textCalls().get(0)).path("content").asString())
                .hasSize(WechatAuditClient.MAX_TEXT_CHARS);
    }

    @Test
    @DisplayName("切段不能把 emoji 的代理对劈成两半")
    void chunkBoundaryDoesNotSplitSurrogatePair() {
        StubApi api = new StubApi().text(textOk("pass", 100));
        // 让第 2500 个字符正好是代理对的高位
        String text = "a".repeat(WechatAuditClient.MAX_TEXT_CHARS - 1) + "😀😀";

        client(api).judge(OPENID, null, text);

        String first = JSON.readTree(api.textCalls().get(0)).path("content").asString();
        assertThat(first).hasSize(WechatAuditClient.MAX_TEXT_CHARS - 1);
        assertThat(Character.isHighSurrogate(first.charAt(first.length() - 1))).isFalse();
    }

    // ------------------------------------------------------------------ 图片与启动

    @Test
    @DisplayName("图片 → 待审（本实现未接入微信的异步图片审核）")
    void imageIsPending() {
        // 上传接口把 PENDING 当"按通过处理"，所以图片照常入库——
        // 这条断言钉住的是"没有假装审过"，不是"审了"
        assertThat(client(new StubApi()).judgeImage(new byte[]{1, 2, 3}, "image/png", OPENID).verdict())
                .isEqualTo(Verdict.PENDING);
    }

    @Test
    @DisplayName("切到 wechat 却没配 appid/secret → 启动即失败")
    void missingCredentialsFailsFast() {
        WechatAuditClient.Config noSecret = new WechatAuditClient.Config("", "",
                4, Duration.ofSeconds(3));

        assertThatThrownBy(() -> new WechatAuditClient(noSecret))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("WECHAT_APPID");
    }

    // ------------------------------------------------------------------ 桩

    private static WechatAuditClient client(StubApi api) {
        return new WechatAuditClient(new WechatAuditClient.Config("wx-test-appid", "secret",
                4, Duration.ofSeconds(3)), api);
    }

    private static String textOk(String suggest, int label) {
        return "{\"errcode\":0,\"errmsg\":\"ok\",\"result\":{\"suggest\":\"" + suggest
                + "\",\"label\":" + label + "},\"trace_id\":\"trace-1\"}";
    }

    private static String tokenOk(String value) {
        return "{\"access_token\":\"" + value + "\",\"expires_in\":7200}";
    }

    /** 只替换 HTTP 那一层：记录发了什么，按 url 返回预设 JSON。 */
    private static final class StubApi extends WechatApi {

        private final List<String> urls = new ArrayList<>();
        private final List<String> payloads = new ArrayList<>();
        private final Deque<String> tokenResponses = new ArrayDeque<>();
        private final Deque<String> textResponses = new ArrayDeque<>();
        private RuntimeException failure;

        StubApi token(String response) {
            tokenResponses.add(response);
            return this;
        }

        StubApi text(String response) {
            textResponses.add(response);
            return this;
        }

        List<String> textCalls() {
            List<String> result = new ArrayList<>();
            for (int i = 0; i < urls.size(); i++) {
                if (urls.get(i).startsWith(WechatAuditClient.TEXT_URL)) {
                    result.add(payloads.get(i));
                }
            }
            return result;
        }

        @Override
        public String post(String url, String body, Duration timeout) {
            urls.add(url);
            payloads.add(body);
            if (failure != null) {
                throw failure;
            }
            if (url.equals(WechatAccessToken.STABLE_TOKEN_URL)) {
                return tokenResponses.isEmpty() ? tokenOk("TOKEN-1") : tokenResponses.poll();
            }
            if (textResponses.isEmpty()) {
                throw new IllegalStateException("测试没给文本审核响应，却发出了请求：" + url);
            }
            return textResponses.size() == 1 ? textResponses.peek() : textResponses.poll();
        }
    }
}
