package io.github.lemnum.growth.infrastructure.persistence.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

/**
 * {@code login_session} 登录票据。
 *
 * <p>存在的唯一理由：静默登录拿不到手机号，短信流程又必须知道"这次是哪个微信发起的"。
 * openid 绝不能由前端传（可伪造），只能服务端暂存、凭 ticket 取回。见 07 §1.1。
 */
@TableName("login_session")
public class LoginSession {

    public static final String STAGE_CREATED = "created";
    public static final String STAGE_SMS_SENT = "sms_sent";
    public static final String STAGE_DONE = "done";

    @TableId(type = IdType.AUTO)
    private Long id;

    private String ticket;
    private String appid;
    private String openid;
    private String unionid;
    private String phone;
    private Long userId;
    private String stage;
    private Long createdAt;
    private Long expireAt;
    private Long consumedAt;

    /** 自增主键：插入后由 MyBatis-Plus 回填，用例层用它串后续写入。 */
    public Long getId() {
        return id;
    }

    protected LoginSession() {
        // MP 需要
    }

    private LoginSession(String ticket, String appid, String openid, String unionid,
                         long now, long expireAt) {
        this.ticket = ticket;
        this.appid = appid;
        this.openid = openid;
        this.unionid = unionid;
        this.stage = STAGE_CREATED;
        this.createdAt = now;
        this.expireAt = expireAt;
    }

    public static LoginSession open(String ticket, String appid, String openid, String unionid,
                                    long now, long expireAt) {
        return new LoginSession(ticket, appid, openid, unionid, now, expireAt);
    }
}
