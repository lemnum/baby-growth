package com.babygrowth.adaptor.controller;

import com.babygrowth.adaptor.web.ApiResponse;
import com.babygrowth.application.auth.AuthService;
import com.babygrowth.application.model.Views.UserView;
import com.babygrowth.application.port.CaptchaPort;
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
    private final CaptchaPort captcha;

    public AuthController(AuthService authService, CaptchaPort captcha) {
        this.authService = authService;
        this.captcha = captcha;
    }

    public record SilentLoginRequest(String code) {
    }

    public record SmsSendRequest(String phone, String ticket, String captchaToken) {
    }

    public record SmsVerifyRequest(String phone, String code, String ticket) {
    }

    @PostMapping("/login/silent")
    public ApiResponse<AuthService.LoginResult> silentLogin(@RequestBody SilentLoginRequest request) {
        return ApiResponse.ok(authService.silentLogin(request.code()));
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
                request.ticket(), clientIp(servletRequest)));
    }

    @GetMapping("/me")
    public ApiResponse<UserView> me(@RequestAttribute("currentUserId") long userId) {
        return ApiResponse.ok(authService.me(userId));
    }

    private static String clientIp(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            return forwarded.split(",")[0].trim();
        }
        return request.getRemoteAddr();
    }
}
