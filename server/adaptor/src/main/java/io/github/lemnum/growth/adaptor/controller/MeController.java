package io.github.lemnum.growth.adaptor.controller;

import io.github.lemnum.growth.adaptor.web.ApiResponse;
import io.github.lemnum.growth.application.auth.AccountCredentialService;
import io.github.lemnum.growth.application.auth.UserProfileService;
import io.github.lemnum.growth.application.model.Views.MeView;
import io.github.lemnum.growth.application.model.Views.RebindView;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 「我的」页：资料、密码、微信绑定。
 *
 * <p>为什么单独一个 Controller 而不是塞进 {@code /api/auth}：鉴权之后的操作不属于"登录"。
 * {@code /api/auth/me} 保留为兼容入口（老测试和旧前端在用），行为与 {@code GET /api/me} 一致。
 *
 * <p>三个写接口返回的都是最新的 {@link MeView}，而不是空响应：
 * 改完之后 {@code hasPassword} / {@code wechatBound} 会变，前端拿返回值直接重绘，
 * 不必再补一次 GET。
 */
@RestController
@RequestMapping("/api/me")
public class MeController {

    private final UserProfileService profileService;
    private final AccountCredentialService credentialService;

    public MeController(UserProfileService profileService,
                        AccountCredentialService credentialService) {
        this.profileService = profileService;
        this.credentialService = credentialService;
    }

    /**
     * 两个字段都可选：只传要改的那个。
     *
     * <p>不用 PATCH 是因为前端只有两个独立入口（改用户名、改昵称），
     * 每个入口只提交自己那一项；PUT + "null 即不改"已经够表达。
     */
    public record UpdateMeRequest(String username, String nickname) {
    }

    /** {@code oldPassword} 只在"已经设过密码"时必填；首次设置密码时传 null。 */
    public record SetPasswordRequest(String oldPassword, String newPassword) {
    }

    /** {@code code} 是 {@code wx.login} 拿到的临时码，必须前端现取。 */
    public record BindWechatRequest(String code) {
    }

    @GetMapping
    public ApiResponse<MeView> me(@RequestAttribute("currentUserId") long userId) {
        return ApiResponse.ok(profileService.me(userId));
    }

    @PutMapping
    public ApiResponse<MeView> update(@RequestAttribute("currentUserId") long userId,
                                      @RequestBody UpdateMeRequest request) {
        return ApiResponse.ok(profileService.update(userId, request.username(), request.nickname()));
    }

    /**
     * 设置或修改密码。
     *
     * <p>已设过密码必须带对旧密码（1035）；没设过直接设。密码规则见 1036。
     */
    @PutMapping("/password")
    public ApiResponse<MeView> setPassword(@RequestAttribute("currentUserId") long userId,
                                           @RequestBody SetPasswordRequest request) {
        return ApiResponse.ok(credentialService.setPassword(userId, request.oldPassword(),
                request.newPassword()));
    }

    /**
     * 绑定微信，之后这个微信打开小程序直接进（免密）。
     *
     * <p>已经绑在别的账号上 → 409/5013，不静默覆盖：家庭里一台平板全家用，
     * 静默覆盖会让上一个绑的人下次打开直接进了别人的账号。
     */
    @PostMapping("/bind-wechat")
    public ApiResponse<MeView> bindWechat(@RequestAttribute("currentUserId") long userId,
                                          @RequestBody BindWechatRequest request) {
        return ApiResponse.ok(credentialService.bindWechat(userId, request.code()));
    }

    /**
     * 换绑微信：把当前微信变成这个账号的登录入口，之前绑过的微信随之失去入口。
     *
     * <p>和 {@code /bind-wechat} 分开而不是加一个 {@code replace} 参数，是因为两者的
     * 前置条件不同（换绑要求账号已有密码，1038），错误码也不同；
     * 合成一个接口会让前端靠一个布尔去猜该处理哪套失败分支。
     *
     * <p>典型链路：新手机用密码登录老账号 → 我的 → 微信 → 换绑 → 之后这个微信免密进入，
     * 旧手机下次打开回到邀请码页，<b>手里那张还没过期的 token 也会立刻失效</b>。
     *
     * <p>返回 {@link Views.RebindView} 而不是 {@code MeView}：换绑会把会话版本号 +1，
     * 当前这台设备用的也是旧版本 token，必须换一张新的，否则换完自己先掉线。
     */
    @PostMapping("/wechat/rebind")
    public ApiResponse<RebindView> rebindWechat(@RequestAttribute("currentUserId") long userId,
                                                @RequestBody BindWechatRequest request) {
        return ApiResponse.ok(credentialService.rebindWechat(userId, request.code()));
    }

    /**
     * 申请注销账号。
     *
     * <p>只做软停用：{@code status=disabled} + {@code disabled_at}，不删数据。
     * 下一次请求就会被拦截器挡在 401（{@code AuthService.me} 校验 status），
     * 所以调用方拿到 200 之后不该再期望能用这个 token。
     *
     * <p>返回空 body 而不是 MeView：注销之后没有"当前用户"可读，
     * 返回一个 status=disabled 的资料只会让前端以为还能继续用。
     */
    @PostMapping("/deactivate")
    public ApiResponse<Void> deactivate(@RequestAttribute("currentUserId") long userId) {
        profileService.deactivate(userId);
        return ApiResponse.ok();
    }
}
