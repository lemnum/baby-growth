package io.github.lemnum.growth.infrastructure.integration.aliyun;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

class AliyunDypnsApiTest {

    @Test
    void percentEncode_按RFC3986而不是表单编码() {
        assertEquals("HC%20Sign", AliyunDypnsApi.percentEncode("HC Sign"));
        assertEquals("%2A", AliyunDypnsApi.percentEncode("*"));
        assertEquals("~", AliyunDypnsApi.percentEncode("~"));
        assertEquals("%E4%BD%A0%E5%A5%BD", AliyunDypnsApi.percentEncode("你好"));
    }

    @Test
    void canonicalQuery_按key字典序且双层编码() {
        Map<String, String> params = new LinkedHashMap<>();
        params.put("Version", "2017-05-25");
        params.put("SignName", "HC Sign");
        params.put("Action", "SendSmsVerifyCode");
        assertEquals("Action=SendSmsVerifyCode&SignName=HC%20Sign&Version=2017-05-25",
                AliyunDypnsApi.canonicalQuery(params));
    }

    @Test
    void 签名向量与独立实现一致() {
        // 用固定的参数集、固定的 secret 验证签名串的构造顺序与 HMAC 结果。
        // 期望值由独立的 Python 实现（urllib.parse.quote + hmac-sha1）算出。
        Map<String, String> params = new LinkedHashMap<>();
        params.put("AccessKeyId", "testid");
        params.put("Action", "SendSmsVerifyCode");
        params.put("Format", "JSON");
        params.put("SignatureMethod", "HMAC-SHA1");
        params.put("SignatureNonce", "fixed-nonce");
        params.put("SignatureVersion", "1.0");
        params.put("Timestamp", "2026-01-01T00:00:00Z");
        params.put("Version", "2017-05-25");
        params.put("PhoneNumber", "13800138000");
        params.put("SignName", "HC Sign");
        params.put("TemplateCode", "100001");
        params.put("TemplateParam", "{\"code\":\"123456\",\"min\":\"5\"}");

        String canonical = AliyunDypnsApi.canonicalQuery(params);
        String stringToSign = "POST&" + AliyunDypnsApi.percentEncode("/")
                + "&" + AliyunDypnsApi.percentEncode(canonical);
        String signature = AliyunDypnsApi.hmacSha1Base64("testsecret&", stringToSign);

        assertEquals("ny1NYNXovOyXViNeS/93G9Aa8Uk=", signature);
    }

    @Test
    void 解析_OK且Success才算成功() {
        AliyunDypnsApi api = new AliyunDypnsApi("id", "secret", "dypnsapi.aliyuncs.com");
        AliyunDypnsApi.Result ok = api.parse("""
                {"Code":"OK","Message":"成功","Success":true,"RequestId":"req-1"}
                """);
        assertTrue(ok.success());
        assertEquals("req-1", ok.requestId());

        // 业务错误是 HTTP 200，只是 Code 不是 OK —— 不能当成发送成功
        AliyunDypnsApi.Result bad = api.parse("""
                {"Code":"BUSINESS_LIMIT_CONTROL","Message":"频控","Success":false,"RequestId":"req-2"}
                """);
        assertFalse(bad.success());
        assertEquals("BUSINESS_LIMIT_CONTROL", bad.code());
    }

    @Test
    void 解析_成功响应的RequestId在Model下() {
        AliyunDypnsApi api = new AliyunDypnsApi("id", "secret", "dypnsapi.aliyuncs.com");
        AliyunDypnsApi.Result ok = api.parse("""
                {"Message":"OK","Model":{"RequestId":"req-in-model","BizId":"9522^0"},
                 "Code":"OK","Success":true}
                """);
        assertTrue(ok.success());
        assertEquals("OK", ok.code());
        assertEquals("req-in-model", ok.requestId());
    }
}
