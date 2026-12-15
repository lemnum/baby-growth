package io.github.lemnum.growth.application.notification;

import io.github.lemnum.growth.application.error.BizException;
import io.github.lemnum.growth.application.port.NotificationRouter;
import io.github.lemnum.growth.application.port.NotificationSender;
import io.github.lemnum.growth.application.port.NotificationStore;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Service;

/**
 * 通知设置用例：读开关、改开关、记授权、下发模板 ID。
 *
 * <p>三条边界很重要：
 * <ol>
 *   <li><b>改开关不碰配额</b>——开关是意愿，配额是能力，关掉再打开不该凭空多出/少掉次数；</li>
 *   <li><b>只认 accept</b>——微信回调里的 reject/ban/filter 都不记次数，记了就会出现"授权失败却涨次数"；</li>
 *   <li><b>模板 ID 运行时下发，不下发凭据</b>——前端必须知道 tmplIds 才能调授权弹窗，
 *       但 AppID / Secret / 接口域名绝不进响应，也不进任何被提交的文件。</li>
 * </ol>
 */
@Service
public class NotificationSettingsService {

    /** 一次性订阅微信侧上限；加再多次微信也不认，台账封顶避免虚假余额。 */
    public static final int MAX_CREDIT = 50;

    private final NotificationStore store;
    private final NotificationRouter router;
    private final Clock clock;

    public NotificationSettingsService(NotificationStore store, NotificationRouter router, Clock clock) {
        this.store = store;
        this.router = router;
        this.clock = clock;
    }

    /**
     * 用本次请求的客户端上下文刷新 binding 的 last_*（异步发送的路由依据）。
     *
     * <p>只在通知接口里做，而不是每个请求都写库：通知域才需要这个上下文，
     * 让所有业务请求都多一次 SQLite 写，收益为零、代价是抢写锁。
     * 用户只要进过设置页或调过授权，last_* 就是新鲜的。
     */
    public void touchContext(long userId, String channel, ClientContext context) {
        if (context == null) {
            return;
        }
        store.touchBinding(userId, channel, null, context, clock.millis());
    }

    public SettingsView settings(long userId, String channel) {
        requireChannel(channel);
        List<NotificationStore.PreferenceRow> rows = store.preferences(userId, channel);
        // 按全部场景补齐：表里没行=从未配置过，用户仍要看到两个开关（默认关闭、配额 0）。
        // 不在 DB 预插默认行，将来加新场景时无需迁移数据。
        java.util.Map<NotificationScene, NotificationStore.PreferenceRow> byScene = new java.util.HashMap<>();
        for (NotificationStore.PreferenceRow row : rows) {
            byScene.put(row.scene(), row);
        }
        List<Item> items = new ArrayList<>();
        for (NotificationScene scene : NotificationScene.values()) {
            NotificationStore.PreferenceRow row = byScene.get(scene);
            items.add(row == null ? new Item(scene.key(), false, 0, 0, 0)
                    : new Item(scene.key(), row.enabled(), row.remaining(),
                    row.grantedTotal(), row.consumedTotal()));
        }
        return new SettingsView(items);
    }

    /** 只改开关；每条 entry 的 sceneKey 都做白名单校验，未知值整体 400。 */
    public SettingsView update(long userId, String channel, List<SwitchEntry> entries) {
        requireChannel(channel);
        long now = clock.millis();
        for (SwitchEntry entry : entries) {
            NotificationScene scene = requireScene(entry.sceneKey());
            store.setPreference(userId, scene, channel, entry.enabled(), now);
        }
        return settings(userId, channel);
    }

    /**
     * 授权回调上报：每个 accept 记 +1，其余结果一律忽略。
     *
     * <p>同时把"授权发生那一刻"的上下文固化到 binding 的 granted_* 字段——
     * header 里的 last_* 会被后续请求刷新，只有这份快照能回答"当初在哪授权"。
     */
    public SettingsView grant(long userId, String channel, ClientContext context,
                              List<GrantEntry> grants) {
        requireChannel(channel);
        long now = clock.millis();
        // 先算有没有 accept：全是 reject 时连 binding 都不该碰，
        // 否则"用户拒绝授权"反而把上次授权的上下文快照冲掉了。
        boolean anyAccepted = grants.stream().anyMatch(entry ->
                "accept".equalsIgnoreCase(entry.result())
                        || "acceptWithAudio".equalsIgnoreCase(entry.result()));
        if (anyAccepted && context != null) {
            store.markGrantedContext(userId, channel, context, now);
        }
        for (GrantEntry entry : grants) {
            NotificationScene scene = requireScene(entry.sceneKey());
            if (!"accept".equalsIgnoreCase(entry.result())
                    && !"acceptWithAudio".equalsIgnoreCase(entry.result())) {
                continue;
            }
            store.grant(userId, scene, channel, MAX_CREDIT, now);
        }
        return settings(userId, channel);
    }

    /** 供客户端 contract 实现层拉模板 ID；只出本渠道的场景→模板映射，不出任何凭据。 */
    public TemplatesView templates(String channel) {
        requireChannel(channel);
        NotificationSender sender = router.sender(channel);
        if (sender == null) {
            return new TemplatesView(List.of());
        }
        // 模板映射由适配器提供；接口方法在 NotificationSender 的可选能力上（见下）
        List<TemplateItem> items = new ArrayList<>();
        if (sender instanceof TemplateProvider provider) {
            for (NotificationScene scene : NotificationScene.values()) {
                String tmplId = provider.templateId(scene);
                if (tmplId != null && !tmplId.isBlank()) {
                    items.add(new TemplateItem(scene.key(), tmplId));
                }
            }
        }
        return new TemplatesView(items);
    }

    private void requireChannel(String channel) {
        if (channel == null || router.sender(channel) == null) {
            throw BizException.badRequest(1000, "未知的通知渠道");
        }
    }

    private static NotificationScene requireScene(String key) {
        NotificationScene scene = NotificationScene.fromKey(key);
        if (scene == null) {
            throw BizException.badRequest(1000, "未知的通知场景");
        }
        return scene;
    }

    /** 适配器可选能力：能下发模板 ID 的渠道（微信订阅消息）实现它。 */
    public interface TemplateProvider {
        String templateId(NotificationScene scene);
    }

    public record SwitchEntry(String sceneKey, boolean enabled) {
    }

    public record GrantEntry(String sceneKey, String result) {
    }

    public record Item(String sceneKey, boolean enabled, int remaining,
                       int grantedTotal, int consumedTotal) {
    }

    public record SettingsView(List<Item> items) {
    }

    public record TemplateItem(String sceneKey, String tmplId) {
    }

    public record TemplatesView(List<TemplateItem> templates) {
    }

    /** header 解析出的上下文入参（body 里的 context）。 */
    public record ContextInput(String platform, String env, String version) {
        public ClientContext toContext() {
            return new ClientContext(ClientContext.ClientPlatform.parse(platform),
                    ClientContext.AppEnv.parse(env), version);
        }
    }
}
