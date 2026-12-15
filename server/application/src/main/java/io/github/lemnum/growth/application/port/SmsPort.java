package io.github.lemnum.growth.application.port;

/** 短信发送端口。发送必须发生在事务之外（07 §1.3 第 7 步）。 */
public interface SmsPort {

    /**
     * @throws RuntimeException 发送失败由用例层捕获，写失败日志并返回 500/9001
     */
    void sendLoginCode(String phone, String code);
}
