package io.github.lemnum.growth.infrastructure.persistence.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

/**
 * {@code sms_send_log} 发送日志。
 *
 * <p>频控**必须查这张表**，不能用内存计数：多实例或进程重启后内存计数归零，
 * 等于把频控关掉（07 §1.2 第 5 步）。
 */
@TableName("sms_send_log")
public class SmsSendLog {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String phone;
    private String scene;
    private String provider;
    private String result;
    private String providerMsgId;
    private String errorCode;
    private String requestIp;
    private Long createdAt;

    protected SmsSendLog() {
        // MP 需要
    }

    private SmsSendLog(String phone, String scene, String result, String errorCode,
                       String requestIp, long now) {
        this.phone = phone;
        this.scene = scene;
        this.provider = "tencent";
        this.result = result;
        this.errorCode = errorCode;
        this.requestIp = requestIp;
        this.createdAt = now;
    }

    public static SmsSendLog ok(String phone, String scene, String requestIp, long now) {
        return new SmsSendLog(phone, scene, "ok", null, requestIp, now);
    }

    public static SmsSendLog fail(String phone, String scene, String errorCode,
                                  String requestIp, long now) {
        return new SmsSendLog(phone, scene, "fail", errorCode, requestIp, now);
    }
}
