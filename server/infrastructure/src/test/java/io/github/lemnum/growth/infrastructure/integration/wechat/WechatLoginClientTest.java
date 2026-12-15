package io.github.lemnum.growth.infrastructure.integration.wechat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.lemnum.growth.application.port.WechatPort.WechatSession;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * {@code jscode2session} 的字段映射与失败语义。
 *
 * <p>全部打桩，不请求微信。价值在<b>三类返回的区分</b>上：
 * 成功、code 无效（{@code errcode}）、网络失败，这三种在调用方是三种不同的处理，
 * 混成一种就会出现"服务端挂了却提示用户重试"。
 */
class WechatLoginClientTest {

    private static final String APPID = "wx-test-appid";
    private static final String SECRET = "test-secret";

    @Test
    @DisplayName("成功：openid 与 unionid 都拿到")
    void successWithUnionid() {
        StubApi api = new StubApi("{\"openid\":\"oAbc\",\"session_key\":\"sk\",\"unionid\":\"uXyz\"}");

        WechatSession session = client(api).exchange("code-1");

        assertThat(session.openid()).isEqualTo("oAbc");
        assertThat(session.unionid()).isEqualTo("uXyz");
    }

    @Test
    @DisplayName("个人主体：没有 unionid 字段 → null，而不是空串")
    void successWithoutUnionid() {
        StubApi api = new StubApi("{\"openid\":\"oAbc\",\"session_key\":\"sk\"}");

        assertThat(client(api).exchange("code-1").unionid()).isNull();
    }

    @Test
    @DisplayName("unionid 是空串也归一成 null：下游拿空串会当成\"有 unionid\"去比对")
    void blankUnionidBecomesNull() {
        StubApi api = new StubApi("{\"openid\":\"oAbc\",\"unionid\":\"\"}");

        assertThat(client(api).exchange("code-1").unionid()).isNull();
    }

    @Test
    @DisplayName("code 无效（40029）→ null，交给调用方转成\"登录失败\"")
    void invalidCodeReturnsNull() {
        StubApi api = new StubApi("{\"errcode\":40029,\"errmsg\":\"invalid code\"}");

        assertThat(client(api).exchange("bad-code")).isNull();
    }

    @Test
    @DisplayName("配置错（40013 invalid appid）也是 null，但日志是 ERROR——这条靠人看日志区分")
    void invalidAppidReturnsNull() {
        StubApi api = new StubApi("{\"errcode\":40013,\"errmsg\":\"invalid appid\"}");

        assertThat(client(api).exchange("code-1")).isNull();
    }

    @Test
    @DisplayName("空 code 不发请求：静默登录拿不到 code 时不该白打一次微信")
    void blankCodeSkipsRequest() {
        StubApi api = new StubApi("{\"openid\":\"oAbc\"}");

        assertThat(client(api).exchange("  ")).isNull();
        assertThat(api.urls).isEmpty();
    }

    @Test
    @DisplayName("没配密钥就抛异常，而不是静默返回 null：这是部署问题，不是用户问题")
    void missingSecretFailsLoudly() {
        WechatLoginClient client = new WechatLoginClient(
                new WechatLoginClient.Config(APPID, "", Duration.ofSeconds(3)), new StubApi("{}"));

        assertThatThrownBy(() -> client.exchange("code-1"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("WECHAT_SECRET");
    }

    @Test
    @DisplayName("请求 URL 带全部四个参数，且 code 做了转义")
    void requestCarriesAllParams() {
        StubApi api = new StubApi("{\"openid\":\"oAbc\"}");

        client(api).exchange("a b&c");

        assertThat(api.urls).hasSize(1);
        assertThat(api.urls.get(0))
                .startsWith(WechatLoginClient.JSCODE2SESSION_URL)
                .contains("appid=" + APPID)
                .contains("secret=" + SECRET)
                .contains("grant_type=authorization_code")
                .contains("js_code=a+b%26c");
    }

    private static WechatLoginClient client(StubApi api) {
        return new WechatLoginClient(
                new WechatLoginClient.Config(APPID, SECRET, Duration.ofSeconds(3)), api);
    }

    /** 只覆盖 GET；POST 不该被登录链路用到，用到就抛。 */
    private static final class StubApi extends WechatApi {

        private final String response;
        private final List<String> urls = new ArrayList<>();

        private StubApi(String response) {
            this.response = response;
        }

        @Override
        public String get(String url, Duration timeout) {
            urls.add(url);
            return response;
        }
    }
}
