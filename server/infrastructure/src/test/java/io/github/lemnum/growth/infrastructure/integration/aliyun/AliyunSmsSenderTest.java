package io.github.lemnum.growth.infrastructure.integration.aliyun;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class AliyunSmsSenderTest {

    private static final Clock FIXED = Clock.fixed(
            Instant.parse("2026-12-07T02:00:00Z"), ZoneOffset.UTC);

    @Test
    void 自定义验证码_传具体码而非占位符且按TTL换算分钟() {
        AtomicReference<String> param = new AtomicReference<>();
        AliyunSmsSender sender = new AliyunSmsSender(
                fakeApi((phone, sign, tpl, templateParam, valid, timeout) -> {
                    param.set(templateParam);
                    return ok();
                }),
                new SmsSendQuota(10, FIXED), "HC Sign", "100001", 300,
                Duration.ofSeconds(1));
        sender.sendLoginCode("13800138000", "123456");

        // 自定义码直接下发，阿里云不校验；min=300/60=5 与模板文案一致
        assertEquals("{\"code\":\"123456\",\"min\":\"5\"}", param.get());
    }

    @Test
    void 业务失败_抛异常且归还额度() {
        SmsSendQuota quota = new SmsSendQuota(10, FIXED);
        AliyunSmsSender sender = new AliyunSmsSender(
                fakeApi((phone, sign, tpl, templateParam, valid, timeout) ->
                        new AliyunDypnsApi.Result(false, "BUSINESS_LIMIT_CONTROL", "频控", "req-1")),
                quota, "HC Sign", "100001", 300, Duration.ofSeconds(1));

        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> sender.sendLoginCode("13800138000", "123456"));
        assertTrue(ex.getMessage().contains("BUSINESS_LIMIT_CONTROL"));
        assertTrue(ex.getMessage().contains("频控"));
        assertEquals(0, quota.usage(), "发送失败不该占着日额度");
    }

    @Test
    void 网络失败_归还额度() {
        SmsSendQuota quota = new SmsSendQuota(10, FIXED);
        AliyunSmsSender sender = new AliyunSmsSender(
                fakeApi((phone, sign, tpl, templateParam, valid, timeout) -> {
                    throw new IllegalStateException("网络挂了");
                }),
                quota, "HC Sign", "100001", 300, Duration.ofSeconds(1));

        assertThrows(IllegalStateException.class,
                () -> sender.sendLoginCode("13800138000", "123456"));
        assertEquals(0, quota.usage());
    }

    @Test
    void 日额度打满_拒绝发送() {
        AtomicInteger calls = new AtomicInteger();
        AliyunSmsSender sender = new AliyunSmsSender(
                fakeApi((phone, sign, tpl, templateParam, valid, timeout) -> {
                    calls.incrementAndGet();
                    return ok();
                }),
                new SmsSendQuota(1, FIXED), "HC Sign", "100001", 300,
                Duration.ofSeconds(1));

        sender.sendLoginCode("13800138000", "111111");
        // 第二条换个号码也不行：额度是账号级硬刹车，防的就是拿一堆号码轮着刷
        assertThrows(IllegalStateException.class,
                () -> sender.sendLoginCode("13900139000", "222222"));
        assertEquals(1, calls.get(), "超限的请求不能真的打到阿里云（花钱）");
    }

    @Test
    void 错误码提示_可操作() {
        assertTrue(AliyunSmsSender.hint("InvalidAccessKeyId").contains("ALIYUN_SMS_ACCESS_KEY_ID"));
        assertTrue(AliyunSmsSender.hint("Forbidden").contains("AliyunDypnsFullAccess"));
        assertTrue(AliyunSmsSender.hint("FUNCTION_NOT_OPENED").contains("短信认证"));
        assertEquals("", AliyunSmsSender.hint("SOME_UNKNOWN_CODE"));
    }

    private static AliyunDypnsApi.Result ok() {
        return new AliyunDypnsApi.Result(true, "OK", "成功", "req-ok");
    }

    /** 用一个记录调用的假 API，避免测试真的发短信花钱。 */
    private static AliyunDypnsApi fakeApi(ApiStub stub) {
        return new AliyunDypnsApi("id", "secret", "dypnsapi.aliyuncs.com") {
            @Override
            public Result sendSmsVerifyCode(String phone, String sign, String tpl,
                                            String param, int valid, Duration timeout) {
                return stub.call(phone, sign, tpl, param, valid, timeout);
            }
        };
    }

    @FunctionalInterface
    private interface ApiStub {
        AliyunDypnsApi.Result call(String phone, String sign, String tpl,
                                   String param, int valid, Duration timeout);
    }
}
