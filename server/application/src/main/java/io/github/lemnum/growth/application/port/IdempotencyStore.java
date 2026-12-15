package io.github.lemnum.growth.application.port;

import java.util.Optional;

/**
 * 客户端幂等（08 §3.4 {@code idempotency_key}）。
 *
 * <p>语义是"同一个 {@code requestId} 只产生一次副作用"：前端进发布页时生成一个 UUID，
 * 弱网重试复用同一个，服务端把首次结果记住直接返回。没有这层，用户连点两次就是两条一模一样的日记。
 *
 * <p>只覆盖"创建型"接口，不用于更新/删除（那些天然幂等或需要版本号）。
 *
 * <p><b>为什么 {@link #saveResult} 返回 boolean 而不是抛异常</b>：数据库唯一键冲突在 Spring 里
 * 没有统一类型——SQLite 的错误码 19 会被 MyBatis 翻成 {@code UncategorizedSQLException}，
 * 不是 {@code DuplicateKeyException}；而用例层又不允许依赖具体驱动去判 {@code SQLiteException}。
 * 所以把"撞键"翻译成 {@code false}，驱动细节留在 infrastructure。
 */
public interface IdempotencyStore {

    /**
     * 查首次成功的结果。
     *
     * @return 首次结果快照；没有、已过期、或不是 done 状态返回 empty
     */
    Optional<String> findResult(long userId, String requestId, long now);

    /**
     * 记住本次结果。
     *
     * @param endpoint 接口标识，如 {@code POST:/api/families/{id}/diaries}
     * @param result   结果快照（发日记存 diaryId 的十进制串）
     * @param expireAt 过期时间，当前 24h
     * @return {@code true} 写入成功；{@code false} 表示同一个 key 已存在（并发的重复提交）
     */
    boolean saveResult(long userId, String requestId, String endpoint, String result,
                       long now, long expireAt);
}
