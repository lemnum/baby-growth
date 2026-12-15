package io.github.lemnum.growth.adaptor.controller;

import io.github.lemnum.growth.adaptor.web.ApiResponse;
import io.github.lemnum.growth.adaptor.web.ClientContextFilter;
import io.github.lemnum.growth.application.notification.ClientContext;
import io.github.lemnum.growth.application.notification.NotificationSettingsService;
import io.github.lemnum.growth.application.notification.NotificationSettingsService.ContextInput;
import io.github.lemnum.growth.application.notification.NotificationSettingsService.GrantEntry;
import io.github.lemnum.growth.application.notification.NotificationSettingsService.SettingsView;
import io.github.lemnum.growth.application.notification.NotificationSettingsService.SwitchEntry;
import io.github.lemnum.growth.application.notification.NotificationSettingsService.TemplatesView;
import io.github.lemnum.growth.application.port.NotificationSender;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 通知设置接口：设置页数据源、开关、授权回调、模板 ID 下发。
 *
 * <p>channel 用 query 参数而不是 PathVariable：本期只有 miniapp_subscribe 一个值，
 * 但保留位置，将来接 App push 时同一个接口换个参数即可，不用再开一套路径。
 */
@RestController
@RequestMapping("/api/me/notification")
public class NotificationController {

    private final NotificationSettingsService settings;

    public NotificationController(NotificationSettingsService settings) {
        this.settings = settings;
    }

    public record UpdateRequest(List<SwitchEntry> items) {
    }

    public record GrantRequest(ContextInput context, List<GrantEntry> grants) {
    }

    @GetMapping("/preferences")
    public ApiResponse<SettingsView> preferences(
            @RequestAttribute("currentUserId") long userId,
            @RequestParam(defaultValue = NotificationSender.CHANNEL_MINIAPP) String channel,
            HttpServletRequest http) {
        settings.touchContext(userId, channel, contextOf(http));
        return ApiResponse.ok(settings.settings(userId, channel));
    }

    private static ClientContext contextOf(HttpServletRequest http) {
        Object attr = http.getAttribute(ClientContextFilter.ATTRIBUTE);
        return attr instanceof ClientContext ctx ? ctx : null;
    }

    @PutMapping("/preferences")
    public ApiResponse<SettingsView> update(
            @RequestAttribute("currentUserId") long userId,
            @RequestParam(defaultValue = NotificationSender.CHANNEL_MINIAPP) String channel,
            @RequestBody UpdateRequest request) {
        return ApiResponse.ok(settings.update(userId, channel,
                request.items() == null ? List.of() : request.items()));
    }

    /**
     * 授权回调上报。body 里的 context 是授权时刻的不可变快照（与 header 的 last_* 不同），
     * 缺省时用 header 解析出的当前上下文兜底。
     */
    @PostMapping("/grants")
    public ApiResponse<SettingsView> grant(
            @RequestAttribute("currentUserId") long userId,
            @RequestParam(defaultValue = NotificationSender.CHANNEL_MINIAPP) String channel,
            @RequestBody GrantRequest request, HttpServletRequest http) {
        ContextInput input = request.context();
        if (input == null) {
            ClientContext ctx = contextOf(http);
            input = ctx == null ? new ContextInput("miniapp", "prod", null)
                    : new ContextInput(ctx.platformValue(), ctx.envValue(), ctx.version());
        }
        return ApiResponse.ok(settings.grant(userId, channel, input.toContext(),
                request.grants() == null ? List.of() : request.grants()));
    }

    /** 供客户端 contract 实现层拉模板 ID；只出场景→模板，不出任何凭据。 */
    @GetMapping("/templates")
    public ApiResponse<TemplatesView> templates(
            @RequestParam(defaultValue = NotificationSender.CHANNEL_MINIAPP) String channel) {
        return ApiResponse.ok(settings.templates(channel));
    }
}
