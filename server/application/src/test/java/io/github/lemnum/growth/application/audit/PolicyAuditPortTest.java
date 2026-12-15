package io.github.lemnum.growth.application.audit;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.lemnum.growth.application.port.AuditPort;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 策略闸门的边界：什么时候放行、关哪个域、改回来是否立即恢复、写错值会怎样。
 *
 * <p>这里全部是纯逻辑，不起容器。要钉住的是三件在线上"错了也不报错"的事：
 * 拼错的值把审核静默关掉、关图片时把文本也一起关掉、改了配置要等重启才生效。
 */
class PolicyAuditPortTest {

    /** 记调用次数：off 时必须一次都不碰真实实现，否则"关了还在发请求"根本看不出来。 */
    private static final class StubAudit implements AuditPort {
        private int judgeCalls;
        private int imageCalls;

        @Override
        public Result judge(String openid, String title, String text) {
            judgeCalls++;
            return Result.reject("来自真实实现");
        }

        @Override
        public Result judgeImage(byte[] content, String mime, String openid) {
            imageCalls++;
            return Result.reject("来自真实实现");
        }
    }

    private final Map<String, String> config = new HashMap<>();
    private final StubAudit delegate = new StubAudit();
    private final PolicyAuditPort port = new PolicyAuditPort(delegate, config::get);

    @Test
    @DisplayName("库里没有这两行时按 enforce：照样委派真实实现")
    void missingConfigEnforces() {
        assertThat(port.judge(null, "标题", "正文").verdict()).isEqualTo(AuditPort.Verdict.REJECT);
        assertThat(port.judgeImage(new byte[0], "image/png", null).verdict())
                .isEqualTo(AuditPort.Verdict.REJECT);
        assertThat(delegate.judgeCalls).isEqualTo(1);
        assertThat(delegate.imageCalls).isEqualTo(1);
    }

    @Test
    @DisplayName("off 时直接 PASS，且一次都不调真实实现")
    void offShortCircuits() {
        config.put(PolicyAuditPort.KEY_TEXT, "off");
        config.put(PolicyAuditPort.KEY_IMAGE, "OFF "); // 大小写与首尾空格都容忍

        assertThat(port.judge(null, null, "随便写").verdict()).isEqualTo(AuditPort.Verdict.PASS);
        assertThat(port.judgeImage(new byte[0], "image/png", null).verdict())
                .isEqualTo(AuditPort.Verdict.PASS);
        assertThat(delegate.judgeCalls).isZero();
        assertThat(delegate.imageCalls).isZero();
    }

    @Test
    @DisplayName("分域：只关图片时文本仍送审")
    void domainsAreIndependent() {
        config.put(PolicyAuditPort.KEY_IMAGE, "off");

        assertThat(port.judge(null, "标题", "正文").verdict()).isEqualTo(AuditPort.Verdict.REJECT);
        assertThat(port.judgeImage(new byte[0], "image/png", null).verdict())
                .isEqualTo(AuditPort.Verdict.PASS);
    }

    @Test
    @DisplayName("改回 enforce 立即恢复，不需要重建端口")
    void switchBackTakesEffectImmediately() {
        config.put(PolicyAuditPort.KEY_IMAGE, "off");
        assertThat(port.judgeImage(new byte[0], "image/png", null).verdict())
                .isEqualTo(AuditPort.Verdict.PASS);

        config.put(PolicyAuditPort.KEY_IMAGE, "enforce");
        assertThat(port.judgeImage(new byte[0], "image/png", null).verdict())
                .isEqualTo(AuditPort.Verdict.REJECT);
    }

    @Test
    @DisplayName("值拼错一律按 enforce：不静默裸奔")
    void garbageFallsBackToEnforce() {
        for (String value : new String[] {"false", "disable", "0", "", "  "}) {
            config.put(PolicyAuditPort.KEY_TEXT, value);
            assertThat(port.judge(null, null, "正文").verdict())
                    .as("值「%s」不该被当成 off", value)
                    .isEqualTo(AuditPort.Verdict.REJECT);
        }
    }
}
