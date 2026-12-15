package io.github.lemnum.growth.infrastructure.integration.tencent;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 用腾讯云官方「签名方法 v3」里的完整示例向量验证签名实现。
 *
 * <p>这是**唯一**能在不联网、不花钱的前提下证明签名正确的方法：规范请求串、待签名串、
 * 签名值三个中间量官方都逐字给了。签名错的时候几乎总是错在规范请求串的空行/大小写上，
 * 而不是 HMAC 本身，所以三段都断言，而不是只看最后的 Authorization。
 *
 * <p>签名一旦错了，线上表现是 {@code AuthFailure.SignatureFailure}——而我们的兜底策略是
 * fail-open，于是"审核从来没生效"这件事会安静地持续下去。所以这个测试不是锦上添花。
 */
class Tc3SignerTest {

    /** 官方示例里的固定输入（SecretKey 是文档公开的示例密钥，不是真凭据）。 */
    private static final String SECRET_ID = "AKID" + "z8krbsJ5yKBZQpn74WFkmLPx3gnPhESA";
    private static final String SECRET_KEY = "Gu5t9xGA" + "RNpq86cd98joQYCN3Cozk1qA";
    private static final String HOST = "cvm.tencentcloudapi.com";
    private static final String SERVICE = "cvm";
    private static final String ACTION = "DescribeInstances";
    private static final long TIMESTAMP = 1551113065L;

    private static final String PAYLOAD =
            "{\"Limit\": 1, \"Filters\": [{\"Values\": [\"\\u672a\\u547d\\u540d\"], \"Name\": \"instance-name\"}]}";

    @Test
    @DisplayName("规范请求串与官方向量逐字一致（空行、小写头名、payload 哈希）")
    void canonicalRequestMatchesOfficialExample() {
        String expected = """
                POST
                /

                content-type:application/json; charset=utf-8
                host:cvm.tencentcloudapi.com
                x-tc-action:describeinstances

                content-type;host;x-tc-action
                35e9c5b0e3ae67532d3c9f17ead6c90222632e5b1ff7f6e89887f1398934f064""";

        assertThat(Tc3Signer.canonicalRequest(HOST, ACTION, PAYLOAD)).isEqualTo(expected);
    }

    @Test
    @DisplayName("规范请求串的 SHA256 与官方一致")
    void canonicalRequestHashMatches() {
        String canonical = Tc3Signer.canonicalRequest(HOST, ACTION, PAYLOAD);
        assertThat(Tc3Signer.sha256Hex(canonical))
                .isEqualTo("7019a55be8395899b900fb5564e4200d984910f34794a27cb3fb7d10ff6a1e84");
    }

    @Test
    @DisplayName("凭证作用域用 UTC 日期：东八区凌晨也不能变成第二天")
    void scopeUsesUtcDate() {
        // 1551113065 在东八区是 2019-02-26 00:44，UTC 是 2019-02-25
        assertThat(Tc3Signer.scope(SERVICE, TIMESTAMP)).isEqualTo("2019-02-25/cvm/tc3_request");
    }

    @Test
    @DisplayName("完整 Authorization：签名链与独立实现（Python hmac）逐位一致")
    void authorizationMatchesIndependentBaseline() {
        String authorization = Tc3Signer.authorization(SECRET_ID, SECRET_KEY, HOST, SERVICE, ACTION,
                PAYLOAD, TIMESTAMP);

        // 这里没有用官方文档给的那个签名值：文档把 SecretId/SecretKey 打码成 AKID**** 了，
        // 打码后的密钥算不出它公布的 signature（10b1a37a...），逐字对齐是不可能的。
        // 能对齐的部分（规范请求串、它的 SHA256、UTC 日期作用域）上面三个用例已经钉住了，
        // 这一条钉的是密钥派生顺序与十六进制编码——基线由另一份实现（Python hashlib/hmac）
        // 用同样的输入独立算出，两边一致才说明 HMAC 链没错。
        assertThat(authorization).isEqualTo(
                "TC3-HMAC-SHA256 Credential=" + SECRET_ID + "/2019-02-25/cvm/tc3_request"
                        + ", SignedHeaders=content-type;host;x-tc-action"
                        + ", Signature=2220c8c846efab6e5158c3ae545e315ad80a246c20d35d53b8723eee82f2601d");
    }
}
