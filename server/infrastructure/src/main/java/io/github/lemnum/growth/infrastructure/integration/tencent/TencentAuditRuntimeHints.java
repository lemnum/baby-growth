package io.github.lemnum.growth.infrastructure.integration.tencent;

import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.aot.hint.MemberCategory;
import org.springframework.aot.hint.RuntimeHints;
import org.springframework.aot.hint.RuntimeHintsRegistrar;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;
import tools.jackson.databind.node.StringNode;
import tools.jackson.databind.node.IntNode;
import tools.jackson.databind.node.LongNode;
import tools.jackson.databind.node.DoubleNode;
import tools.jackson.databind.node.BooleanNode;
import tools.jackson.databind.node.NullNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.MissingNode;

/**
 * 腾讯云审核客户端的 native 反射登记。
 *
 * <p>只在 AOT 阶段用 provider=tencent 编译时才会用到（见 audit.md §6）。
 * 两处缺 hints 都会让 native 启动后审核静默失效：
 *
 * <ul>
 *   <li><b>java.net.http</b>：{@code HttpClient.newBuilder()} 在 native 下要靠
 *       GraalVM 的 JDK 支持，显式登记可避免 BodyHandlers / BodyPublishers 的签名类被裁掉。
 *   <li><b>Jackson 树模型</b>：{@code ObjectMapper.readTree} / {@code createObjectNode}
 *       返回的具体节点类型（ObjectNode / TextNode / ...）若没登记，native 下
 *       第一次解析响应就抛 NoClassDefFoundError，被客户端 catch 成 PENDING（fail-open）。
 * </ul>
 */
public class TencentAuditRuntimeHints implements RuntimeHintsRegistrar {

    private static final Logger log = LoggerFactory.getLogger(TencentAuditRuntimeHints.class);

    private static final Class<?>[] JACKSON_NODES = {
            ObjectMapper.class, JsonNode.class, ObjectNode.class, ArrayNode.class,
            StringNode.class, IntNode.class, LongNode.class, DoubleNode.class,
            BooleanNode.class, NullNode.class, MissingNode.class
    };

    private static final Class<?>[] HTTP_TYPES = {
            HttpClient.class, HttpRequest.class, HttpResponse.class, HttpTimeoutException.class,
            HttpClient.Version.class, Duration.class
    };

    @Override
    public void registerHints(RuntimeHints hints, ClassLoader classLoader) {
        for (Class<?> type : JACKSON_NODES) {
            hints.reflection().registerType(type,
                    MemberCategory.INVOKE_DECLARED_CONSTRUCTORS,
                    MemberCategory.INVOKE_PUBLIC_METHODS);
        }
        for (Class<?> type : HTTP_TYPES) {
            hints.reflection().registerType(type,
                    MemberCategory.INVOKE_DECLARED_CONSTRUCTORS,
                    MemberCategory.INVOKE_PUBLIC_METHODS);
        }
        log.debug("已登记腾讯云审核 native hints：Jackson {} 类，HTTP {} 类",
                JACKSON_NODES.length, HTTP_TYPES.length);
    }
}
