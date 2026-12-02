package com.babygrowth.infrastructure.integration;

import com.babygrowth.application.port.AuditPort;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * 本地的内容审核假实现：不接腾讯云，用配置项决定裁决，好让四态都能被跑出来。
 *
 * <p>{@code app.audit.mock-verdict} 取 {@code pass}（默认）/ {@code reject} / {@code auditing}：
 * <ul>
 *   <li>{@code pass} —— 正常路径，发布后立即可见</li>
 *   <li>{@code reject} —— 验证"仅作者可见 + 可编辑重提"</li>
 *   <li>{@code auditing} —— 验证"超时转异步"，发布返回 200 但家人看不到</li>
 * </ul>
 *
 * <p>为什么做成配置而不是按内容关键词：比"正文里含某词就驳回"更可控，
 * 也让 QA 不用为了测驳回特意输入奇怪内容。真实实现接
 * {@code AUDIT_PROVIDER=tencent}，这个类就不再生效。
 */
@Component
@ConditionalOnProperty(value = "app.audit.provider", havingValue = "mock", matchIfMissing = true)
public class MockAuditClient implements AuditPort {

    private static final Logger log = LoggerFactory.getLogger(MockAuditClient.class);

    private final String verdict;

    public MockAuditClient(@Value("${app.audit.mock-verdict:pass}") String verdict) {
        this.verdict = verdict == null ? "pass" : verdict.trim().toLowerCase();
        if ("reject".equals(this.verdict) || "auditing".equals(this.verdict)
                || "pending".equals(this.verdict)) {
            // 这两种是测试专用档位：日志是 INFO，它们本来就只在测试里出现
            log.info("内容审核使用假实现，裁决={}", this.verdict);
        } else {
            // pass 档位等于**关掉审核**，而它又是默认值——所以必须是 WARN。
            // 这条日志是"上线后发现审核从没生效"的唯一线索：
            // 系统不会因为它报错，内容也不会因为它在用户侧表现异常
            log.warn("内容审核处于关闭状态（AUDIT_PROVIDER=mock, mock-verdict=pass）："
                    + "所有文本与图片都会直接通过，不做任何检测。上架前请切到 provider=tencent"
                    + " 或接入其他审核实现，否则用户发布的内容没有任何把关");
        }
    }

    @Override
    public Result judge(String openid, String title, String text) {
        return switch (verdict) {
            case "reject" -> Result.reject("内容包含不适合发布的信息，请修改后重试");
            case "auditing", "pending" -> Result.pending();
            default -> Result.pass();
        };
    }

    /**
     * 图片走同一套裁决：{@code reject} 时上传直接失败并不落盘，用来验证"先审后存"这条路径。
     *
     * <p>真实实现要看图（涉黄/涉暴/二维码），假实现只看配置——别在假实现里编造
     * "体积过大"之类的规则，那会让人误以为有检测。
     */
    @Override
    public Result judgeImage(byte[] content, String mime, String openid) {
        return switch (verdict) {
            case "reject" -> Result.reject("这张图片不符合要求，请更换一张");
            case "auditing", "pending" -> Result.pending();
            default -> Result.pass();
        };
    }
}
