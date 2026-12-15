package io.github.lemnum.growth.application.audit;

import io.github.lemnum.growth.application.port.AuditPort;
import io.github.lemnum.growth.application.port.SystemConfigPort;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 按 {@code system_config} 里的策略开关包装真实审核实现。
 *
 * <p>只做一件事：开关为 {@code off} 时直接放行，否则原样委派。选型（mock / tencent / wechat）、
 * 密钥、超时都不在这里决定——那些是启动期的事，运行期改不了也不该改。
 *
 * <p><b>为什么是装饰器而不是改两个调用点</b>：文本走 {@code AuditDispatcher}、档案图走
 * {@code ProfileImageAudit}，两条路径的"没结论怎么办"完全不同（异步可停 PENDING，
 * 同步必须 PASS）。在端口上拦一层，两条路径的策略天然一致，也不用把"审核关了吗"
 * 这个判断复制进业务代码。
 *
 * <p><b>不加缓存</b>：{@link SystemConfigPort} 的实现是单行主键查询，SQLite 本地读的开销
 * 远小于一次配置变更后"改了没生效"的排查成本。代价是每次审核多一次读，
 * 但审核本身要么是 HTTP 往返、要么是本地 mock，这点开销可忽略。
 *
 * <p><b>fail-safe</b>：只有明确等于 {@code off} 才关；null、空串、拼错（{@code false} /
 * {@code disable} / {@code OFF }）一律按 {@code enforce} 处理。配置写错时宁可继续审，
 * 也不要静默裸奔。
 */
public class PolicyAuditPort implements AuditPort {

    static final String KEY_TEXT = "audit_text_mode";
    static final String KEY_IMAGE = "audit_image_mode";
    static final String MODE_OFF = "off";

    private static final Logger log = LoggerFactory.getLogger(PolicyAuditPort.class);

    private final AuditPort delegate;
    private final SystemConfigPort config;

    /** 只在首次读到 off 时打一条 info：之后每次审核都打会把日志刷满。 */
    private volatile boolean textOffAnnounced;
    private volatile boolean imageOffAnnounced;

    public PolicyAuditPort(AuditPort delegate, SystemConfigPort config) {
        this.delegate = delegate;
        this.config = config;
    }

    @Override
    public Result judge(String openid, String title, String text) {
        if (off(KEY_TEXT, !textOffAnnounced, "文本")) {
            textOffAnnounced = true;
            return Result.pass();
        }
        return delegate.judge(openid, title, text);
    }

    @Override
    public Result judgeImage(byte[] content, String mime, String openid) {
        if (off(KEY_IMAGE, !imageOffAnnounced, "图片")) {
            imageOffAnnounced = true;
            return Result.pass();
        }
        return delegate.judgeImage(content, mime, openid);
    }

    private boolean off(String key, boolean announce, String domain) {
        String mode = config.value(key);
        if (mode == null || !MODE_OFF.equalsIgnoreCase(mode.trim())) {
            return false;
        }
        if (announce) {
            log.info("内容审核已按配置关闭 domain={} key={}（配置改回 enforce 立即恢复，无需重启）",
                    domain, key);
        }
        return true;
    }
}
