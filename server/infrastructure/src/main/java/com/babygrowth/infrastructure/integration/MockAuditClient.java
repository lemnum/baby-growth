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
        log.info("内容审核使用假实现，裁决={}", this.verdict);
    }

    @Override
    public Result judge(String title, String text) {
        return switch (verdict) {
            case "reject" -> Result.reject("内容包含不适合发布的信息，请修改后重试");
            case "auditing", "pending" -> Result.pending();
            default -> Result.pass();
        };
    }

    /**
     * 图片走同一套裁决：{@code reject} 时上传直接失败并被删盘，用来验证"先审后存"这条路径。
     *
     * <p>真实实现要看图（涉黄/涉暴/二维码），假实现只看配置——所以这里的 {@code size}/{@code width}
     * 参数只是留给真实实现用的，别在假实现里编造"体积过大"之类的规则，那会让人误以为有检测。
     */
    @Override
    public Result judgeImage(String mime, long size, int width, int height) {
        return switch (verdict) {
            case "reject" -> Result.reject("这张图片不符合要求，请更换一张");
            case "auditing", "pending" -> Result.pending();
            default -> Result.pass();
        };
    }
}
