package io.github.lemnum.growth.infrastructure.integration.aliyun;

import io.github.lemnum.growth.application.port.SmsPort;
import java.time.Clock;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;

/**
 * 阿里云号码认证服务（PNVS）短信认证：只负责把验证码送到，验证码本身由本项目生成和校验。
 *
 * <p><b>为什么不用阿里云的生成+校验闭环</b>：{@code AuthService} 已经把验证码
 * SHA-256 后落库、带失败次数与一次性消费（07 §1）。改用阿里云 {@code CheckSmsVerifyCode}
 * 就得把这套本地状态整个搬走，还得把 openid/ticket 的绑定重新设计。所以
 * {@code TemplateParam} 传具体码（{@code {"code":"123456","min":"5"}}），
 * 阿里云文档明确说这条路"阿里云接口无法校验"——正好，我们不需要它校验。
 *
 * <p><b>为什么选阿里云而不是腾讯云</b>：腾讯云自 2025-09-18 起不再支持个人自用资质，
 * 国内短信签名无法对个人主体报备；CloudBase 内置短信包自 2026-11-13 下线。
 * 阿里云短信认证是个人实名即可开通、免签名免模板的现役方案。
 *
 * <p><b>签名和模板从哪来</b>：号码认证控制台 → 短信认证参数配置 → 赠送签名/模板，
 * 系统赠送的签名必须配系统赠送的模板，不支持自定义。配置见 {@code app.sms.aliyun.*}。
 *
 * <p>发送仍然发生在事务之外（{@code AuthService} 的约定不变）。
 */
public class AliyunSmsSender implements SmsPort {

    private static final Logger log = LoggerFactory.getLogger(AliyunSmsSender.class);

    private final AliyunDypnsApi api;
    private final SmsSendQuota quota;
    private final String signName;
    private final String templateCode;
    private final int validSeconds;
    private final Duration timeout;

    @Autowired
    public AliyunSmsSender(
            @Value("${app.sms.aliyun.access-key-id:}") String accessKeyId,
            @Value("${app.sms.aliyun.access-key-secret:}") String accessKeySecret,
            @Value("${app.sms.aliyun.endpoint:" + AliyunDypnsApi.ENDPOINT + "}") String endpoint,
            @Value("${app.sms.aliyun.sign-name:}") String signName,
            @Value("${app.sms.aliyun.template-code:}") String templateCode,
            @Value("${app.sms.code-ttl-seconds:300}") int validSeconds,
            @Value("${app.sms.aliyun.timeout-ms:3000}") long timeoutMs,
            @Value("${app.sms.aliyun.daily-limit:100}") int dailyLimit,
            Clock clock) {
        // 密钥缺失时启动就失败，不留到第一次发验证码才暴露——否则本地/测试环境
        // 一切正常（log 实现），切到 aliyun 才发现配置没给，登录已经挂了。
        if (isBlank(accessKeyId) || isBlank(accessKeySecret)
                || isBlank(signName) || isBlank(templateCode)) {
            throw new IllegalStateException(
                    "SMS_PROVIDER=aliyun 时必须配置 ALIYUN_SMS_ACCESS_KEY_ID / "
                            + "ALIYUN_SMS_ACCESS_KEY_SECRET / ALIYUN_SMS_SIGN_NAME / "
                            + "ALIYUN_SMS_TEMPLATE_CODE");
        }
        this.api = new AliyunDypnsApi(accessKeyId, accessKeySecret, endpoint);
        this.quota = new SmsSendQuota(dailyLimit, clock);
        this.signName = signName;
        this.templateCode = templateCode;
        this.validSeconds = validSeconds;
        this.timeout = Duration.ofMillis(timeoutMs);
        log.info("短信接入阿里云短信认证：sign={} template={} 密钥={} 日上限={}",
                signName, templateCode, mask(accessKeyId), dailyLimit);
    }

    /** 测试用：直接注入假 API 和假额度，不碰 Spring、不碰真实配置。 */
    AliyunSmsSender(AliyunDypnsApi api, SmsSendQuota quota, String signName,
                    String templateCode, int validSeconds, Duration timeout) {
        this.api = api;
        this.quota = quota;
        this.signName = signName;
        this.templateCode = templateCode;
        this.validSeconds = validSeconds;
        this.timeout = timeout;
    }

    @Override
    public void sendLoginCode(String phone, String code) {
        if (!quota.tryReserve()) {
            throw new IllegalStateException("今日短信发送额度已用尽，请稍后再试");
        }
        // 模板变量是 ${code} 和 ${min}（见控制台的模板内容），所以 JSON key 就是 code/min。
        // min 用向下取整的分钟数：300 秒 → 5 分钟，与模板文案一致，也不夸大有效期。
        int minutes = Math.max(1, validSeconds / 60);
        String templateParam = "{\"code\":\"" + code + "\",\"min\":\"" + minutes + "\"}";

        AliyunDypnsApi.Result result;
        try {
            result = api.sendSmsVerifyCode(phone, signName, templateCode,
                    templateParam, validSeconds, timeout);
        } catch (RuntimeException ex) {
            quota.refund();
            throw ex;
        }
        if (!result.success()) {
            quota.refund();
            throw new IllegalStateException("短信发送失败 code=" + result.code()
                    + " message=" + result.message() + " requestId=" + result.requestId()
                    + hint(result.code()));
        }
        log.debug("短信已提交 phone={} requestId={}", maskPhone(phone), result.requestId());
    }

    /** 把错误码翻成"该去干什么"——与 TencentAuditClient.hint 同一套写法。 */
    static String hint(String code) {
        if (code == null) {
            return "";
        }
        return switch (code) {
            case "InvalidAccessKeyId", "SignatureNotMatch", "SignatureNonce" ->
                    "（密钥无效或签名不匹配：核对 ALIYUN_SMS_ACCESS_KEY_ID / ACCESS_KEY_SECRET，"
                            + "以及本机时钟是否偏差过大）";
            case "Forbidden", "NoPermission", "AccessDenied" ->
                    "（RAM 子用户没有 dypns:SendSmsVerifyCode 权限：附加 AliyunDypnsFullAccess）";
            case "FUNCTION_NOT_OPENED" ->
                    "（未开通短信认证：号码认证服务控制台开启「短信认证」，注意不是「短信服务」）";
            case "MOBILE_NUMBER_ILLEGAL" -> "（手机号格式不合法，仅支持中国大陆 86 号段）";
            case "BUSINESS_LIMIT_CONTROL" -> "（触发阿里云侧频控：同号码发送过快或当日次数超限）";
            case "INVALID_PARAMETERS" -> "（参数不合法：核对赠送签名名与模板 Code 是否配套）";
            default -> "";
        };
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private static String maskPhone(String phone) {
        return phone == null || phone.length() < 7 ? "***"
                : phone.substring(0, 3) + "****" + phone.substring(phone.length() - 4);
    }

    private static String mask(String value) {
        return value == null || value.length() <= 6 ? "***" : value.substring(0, 6) + "***";
    }
}
