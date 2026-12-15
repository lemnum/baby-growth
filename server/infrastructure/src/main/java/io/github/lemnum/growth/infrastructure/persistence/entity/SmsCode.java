package io.github.lemnum.growth.infrastructure.persistence.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

/** {@code sms_code} 验证码。只存哈希，不存明文。 */
@TableName("sms_code")
public class SmsCode {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String phone;
    private String scene;
    private String codeHash;
    private String ticket;
    private Long expireAt;
    private Integer verifyFailCount;
    private Long usedAt;
    private String requestIp;
    private Long createdAt;

    /** 自增主键：插入后由 MyBatis-Plus 回填，用例层用它串后续写入。 */
    public Long getId() {
        return id;
    }

    protected SmsCode() {
        // MP 需要
    }

    private SmsCode(String phone, String scene, String codeHash, String ticket,
                    long now, long expireAt, String requestIp) {
        this.phone = phone;
        this.scene = scene;
        this.codeHash = codeHash;
        this.ticket = ticket;
        this.expireAt = expireAt;
        this.verifyFailCount = 0;
        this.requestIp = requestIp;
        this.createdAt = now;
    }

    public static SmsCode issue(String phone, String scene, String codeHash, String ticket,
                                long now, long expireAt, String requestIp) {
        return new SmsCode(phone, scene, codeHash, ticket, now, expireAt, requestIp);
    }
}
