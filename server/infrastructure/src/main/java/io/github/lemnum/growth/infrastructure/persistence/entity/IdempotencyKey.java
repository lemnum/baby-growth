package io.github.lemnum.growth.infrastructure.persistence.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

/**
 * {@code idempotency_key} 客户端幂等记录（08 §3.4）。
 *
 * <p>唯一索引 {@code ux_idem(user_id, idem_key)} 是幂等的判定依据：插入成功 = 第一次提交，
 * 撞索引 = 重复提交。刷新 token 那种"先查后插"在并发下没用，最终还得靠唯一键兜底。
 *
 * <p>{@code result_json} 存首次成功的响应快照。当前只有发日记会用它，值是 {@code diaryId}
 * 的十进制串（如 {@code "21"}，本身就是合法 JSON number），读的时候直接 parse，不引 JSON 库。
 */
@TableName("idempotency_key")
public class IdempotencyKey {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long userId;
    private String idemKey;
    private String endpoint;
    private String status;
    private String resultJson;
    private Long createdAt;
    private Long expireAt;

    public Long getId() {
        return id;
    }

    protected IdempotencyKey() {
        // MyBatis / MP 需要
    }

    private IdempotencyKey(long userId, String idemKey, String endpoint, String resultJson,
                           long createdAt, long expireAt) {
        this.userId = userId;
        this.idemKey = idemKey;
        this.endpoint = endpoint;
        this.status = "done";
        this.resultJson = resultJson;
        this.createdAt = createdAt;
        this.expireAt = expireAt;
    }

    /** 一次成功的请求：直接落 done，不做 processing 中间态（SQLite 单写者，没有真并发窗口）。 */
    public static IdempotencyKey done(long userId, String idemKey, String endpoint,
                                      String resultJson, long now, long expireAt) {
        return new IdempotencyKey(userId, idemKey, endpoint, resultJson, now, expireAt);
    }
}
