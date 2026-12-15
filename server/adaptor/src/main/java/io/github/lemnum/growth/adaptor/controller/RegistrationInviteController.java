package io.github.lemnum.growth.adaptor.controller;

import io.github.lemnum.growth.adaptor.web.ApiResponse;
import io.github.lemnum.growth.application.auth.RegistrationInviteService;
import io.github.lemnum.growth.application.model.Views.RegistrationInviteView;
import java.util.List;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 注册邀请（平台级）管理端。
 *
 * <p><b>和 {@code /api/families/{id}/invites} 是两套东西</b>：这里是"谁能成为用户"，
 * 那里是"谁能进这个家庭"。权限主体也不同：这里要 ROLE_ADMIN，那里要家庭 owner。
 *
 * <p>三种载体（{@code code|phone|email}）的字段都在，但能不能生成由配置
 * {@code registration_invite_channels} 决定——默认 {@code code,phone}。手机号和邀请码
 * 是同一件事的两种凭证：前者绑一个号码，后者不绑对象。关掉的载体返回 {@code 400/1030}，
 * 不是 404：接口是存在的，只是暂时不开放。
 */
@RestController
@RequestMapping("/api/admin/registration-invites")
public class RegistrationInviteController {

    private final RegistrationInviteService inviteService;

    public RegistrationInviteController(RegistrationInviteService inviteService) {
        this.inviteService = inviteService;
    }

    /**
     * @param channel     {@code code}（不绑对象）/ {@code phone} / {@code email}
     * @param targetValue phone/email 时必填
     * @param ttlHours    有效期（小时），null 用配置默认（24）
     * @param maxUses     可用次数，null 用配置默认（1）
     */
    public record CreateInviteRequest(String channel, String targetValue,
                                      Integer ttlHours, Integer maxUses) {
    }

    @PostMapping
    public ApiResponse<RegistrationInviteView> create(@RequestAttribute("currentUserId") long userId,
                                                      @RequestBody CreateInviteRequest request) {
        return ApiResponse.ok(inviteService.create(userId, request.channel(), request.targetValue(),
                request.ttlHours(), request.maxUses()));
    }

    @GetMapping
    public ApiResponse<List<RegistrationInviteView>> list(@RequestAttribute("currentUserId") long userId) {
        return ApiResponse.ok(inviteService.list(userId));
    }

    @DeleteMapping("/{inviteId}")
    public ApiResponse<Void> revoke(@RequestAttribute("currentUserId") long userId,
                                    @PathVariable long inviteId) {
        inviteService.revoke(userId, inviteId);
        return ApiResponse.ok(null);
    }
}
