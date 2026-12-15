package io.github.lemnum.growth.infrastructure.integration;

import io.github.lemnum.growth.application.port.SmsPort;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 本地短信发送：只写日志，不发真实短信。
 *
 * <p>接真短信时换一个实现即可（当前是 {@code SMS_PROVIDER=aliyun}，见
 * {@code AliyunSmsSender}），关键约定不变：<b>发送必须在事务之外</b>，
 * 失败由用例层记 {@code sms_send_log} 并返回 500/9001。
 *
 * <p>验证码本身照常存哈希、照常走频控——假的只是"送达"这一步，
 * 不能因为本地开发就把频控和一次性校验也一起跳过。
 */
public class LoggingSmsSender implements SmsPort {

    private static final Logger log = LoggerFactory.getLogger(LoggingSmsSender.class);

    @Override
    public void sendLoginCode(String phone, String code) {
        log.info("【本地短信】发送登录验证码 phone={} code={}", mask(phone), code);
    }

    private static String mask(String phone) {
        return phone == null || phone.length() < 7
                ? "***"
                : phone.substring(0, 3) + "****" + phone.substring(phone.length() - 4);
    }
}
