package io.github.lemnum.growth.adaptor.controller;

import io.github.lemnum.growth.adaptor.web.ApiResponse;
import io.github.lemnum.growth.application.auth.AuthService;
import io.github.lemnum.growth.application.auth.UserProfileService;
import io.github.lemnum.growth.application.model.Views.MeView;
import io.github.lemnum.growth.application.port.CaptchaPort;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 登录三入口 + 当前用户。
 *
 * <p>三个接口共用一张 {@code login_ticket}：{@code silent} 返回它，{@code sms/send} 与
 * {@code sms/verify} 必须带上它。前端全程不接触 openid。
 */
@RestController
@RequestMapping("/api/auth")
public class AuthController {

    private final AuthService authService;
    private final UserProfileService profileService;
    private final CaptchaPort captcha;

    public AuthController(AuthService authService, UserProfileService profileService, CaptchaPort captcha) {
        this.authService = authService;
        this.profileService = profileService;
        this.captcha = captcha;
    }

    public record SilentLoginRequest(String code) {
    }

    public record SmsSendRequest(String phone, String ticket, String captchaToken) {
    }

    /**
     * 校验短信验证码。
     *
     * <p>{@code bindWechat} 是登录页那个默认勾上的「用本微信直接进入」。缺省（不传）按
     * {@code true} 处理——手机号是小程序里最自然的准入凭证，绑上之后下次打开直接静默登录，
     * 不用再收一次短信。不传这个字段的老客户端因此自动获得"顺手绑定"，不需要改代码。
     *
     * <p>它在这里是布尔而不是 {@code wx.login} 的 code：{@code ticket} 是 {@code silentLogin}
     * 建的，openid 已经在服务端手上，让前端再换一张 code 只会多一次微信侧往返和一个失败分支。
     *
     * <p>取消勾选时**不改动任何绑定关系**，也不递增会话版本号（不会踢掉其他设备）。
     */
    public record SmsVerifyRequest(String phone, String code, String ticket, Boolean bindWechat) {
    }

    /** 凭注册邀请码建号。{@code ticket} 来自 {@code login/silent} 返回的 {@code needInvite} 分支。 */
    public record RegisterInviteRequest(String code, String ticket) {
    }

    /**
     * 用户名 + 密码登录。Web 端、其他客户端、以及"手机不在手边"时用。
     *
     * <p>{@code bindWechatCode} 是登录页"绑定当前微信"勾选框（默认勾上）带过来的
     * {@code wx.login} 临时码。传了就顺手把当前微信绑到这个账号上（语义是换绑：旧微信失去入口），
     * 下次打开小程序静默登录直接命中，不用再输密码；不传就是纯密码登录，不动微信绑定。
     *
     * <p>它只在密码<b>校验通过之后</b>才被使用，所以不存在"用错密码把微信号抢走"。
     * 这个微信已经绑在别的账号上 → 409/5013，整次登录失败：勾了绑定却静默跳过，
     * 用户会以为绑上了，下次打开又回到登录页。
     */
    public record PasswordLoginRequest(String username, String password, String bindWechatCode) {
    }

    @PostMapping("/login/silent")
    public ApiResponse<AuthService.LoginResult> silentLogin(@RequestBody SilentLoginRequest request) {
        return ApiResponse.ok(authService.silentLogin(request.code()));
    }

    /**
     * 用户名 + 密码登录。
     *
     * <p>公开接口。失败一律 1034「用户名或密码不正确」，不区分用户名不存在 / 密码错，
     * 所以前端不要按 code 分支做不同提示——分支本身就是给爆破者的信息。
     *
     * <p>限流按用户名与 IP 双向做（{@code PasswordLoginThrottle}），超限返回 429/6004。
     */
    @PostMapping("/login/password")
    public ApiResponse<AuthService.LoginResult> loginByPassword(@RequestBody PasswordLoginRequest request,
                                                                HttpServletRequest servletRequest) {
        return ApiResponse.ok(authService.loginByPassword(request.username(), request.password(),
                clientIp(servletRequest), request.bindWechatCode()));
    }

    /**
     * 凭邀请码注册。
     *
     * <p>公开接口（不需要 token）：这时用户还没有账号。防刷靠"码本身是一次性 + 有时限"，
     * 而不是靠登录态——他没有登录态。
     */
    @PostMapping("/register/invite")
    public ApiResponse<AuthService.LoginResult> registerByInvite(@RequestBody RegisterInviteRequest request) {
        return ApiResponse.ok(authService.registerByInvite(request.code(), request.ticket()));
    }

    /**
     * 入口配置（公开只读）。
     *
     * <p>目前只回 {@code demoEnabled}：系统配置 {@code demo_mode_enabled} 的当前值。
     * 小程序在未登录时先读它——开着就把无账号访客带进可浏览的示例态，关着就走原来的登录页。
     * 它不依赖 token（这时用户还没有 token），所以挂在 {@code /api/auth} 的公开路径下。
     */
    @GetMapping("/entry-config")
    public ApiResponse<AuthService.EntryConfig> entryConfig() {
        return ApiResponse.ok(authService.entryConfig());
    }

    /**
     * 图形验证凭证。
     *
     * <p>本期实现只发一次性 token、不画图（见 {@code InMemoryCaptchaService}），
     * 但"后端必须校验"这条已经生效——没有它，短信接口可被脚本直接刷。
     */
    @GetMapping("/captcha")
    public ApiResponse<Map<String, String>> captcha() {
        return ApiResponse.ok(Map.of("captchaToken", captcha.issue()));
    }

    @PostMapping("/sms/send")
    public ApiResponse<Map<String, Integer>> sendSms(@RequestBody SmsSendRequest request,
                                                     HttpServletRequest servletRequest) {
        int retryAfter = authService.sendLoginCode(request.phone(), request.ticket(),
                request.captchaToken(), clientIp(servletRequest));
        return ApiResponse.ok(Map.of("retryAfterSeconds", retryAfter));
    }

    @PostMapping("/sms/verify")
    public ApiResponse<AuthService.LoginResult> verifySms(@RequestBody SmsVerifyRequest request,
                                                          HttpServletRequest servletRequest) {
        return ApiResponse.ok(authService.verifyLoginCode(request.phone(), request.code(),
                request.ticket(), clientIp(servletRequest), request.bindWechat()));
    }

    /**
     * token 续期（滑动过期）。
     *
     * <p>需要 token：拦截器已经验过签、比过 {@code status} 与 {@code token_version}，
     * 所以这里只负责按库里当前版本重签一张、到期时间从此刻重算。
     *
     * <p><b>存在的理由</b>：token 7 天到期且原本没有刷新机制，而静默登录认的是微信 openid——
     * 用密码登录且没绑微信的账号（比如只有运维在用的管理员号）第 8 天起每次都要重输密码。
     * 有了续期，只要 7 天内打开过就不掉线；反过来，"换了设备"仍然要重新登录，
     * 因为新设备手上没有这张 token。
     */
    @PostMapping("/token/refresh")
    public ApiResponse<AuthService.LoginResult> refreshToken(@RequestAttribute("currentUserId") long userId) {
        return ApiResponse.ok(authService.refreshToken(userId));
    }

    /**
     * 当前用户资料。与 {@code GET /api/me} 等价，保留是因为老前端与测试在用。
     *
     * <p>返回 {@code MeView} 而不是旧的 {@code UserView}：多出来的 {@code usernameChangeable}
     * 是"能不能改用户名"的服务端判定，前端不该自己拿 count 比阈值。
     */
    @GetMapping("/me")
    public ApiResponse<MeView> me(@RequestAttribute("currentUserId") long userId) {
        return ApiResponse.ok(profileService.me(userId));
    }

    private static String clientIp(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            return forwarded.split(",")[0].trim();
        }
        return request.getRemoteAddr();
    }
}
