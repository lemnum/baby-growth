package io.github.lemnum.growth.infrastructure.persistence.store;

import io.github.lemnum.growth.application.port.IdempotencyStore;
import io.github.lemnum.growth.infrastructure.persistence.entity.IdempotencyKey;
import io.github.lemnum.growth.infrastructure.persistence.mapper.IdempotencyKeyMapper;
import java.util.Optional;
import org.springframework.stereotype.Component;

/** {@link IdempotencyStore} 的 MyBatis 实现。 */
@Component
public class IdempotencyStoreImpl implements IdempotencyStore {

    private final IdempotencyKeyMapper mapper;

    public IdempotencyStoreImpl(IdempotencyKeyMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public Optional<String> findResult(long userId, String requestId, long now) {
        return Optional.ofNullable(mapper.findResultJson(userId, requestId, now));
    }

    @Override
    public boolean saveResult(long userId, String requestId, String endpoint, String result,
                              long now, long expireAt) {
        try {
            mapper.insert(IdempotencyKey.done(userId, requestId, endpoint, result, now, expireAt));
            return true;
        } catch (RuntimeException ex) {
            if (isUniqueViolation(ex)) {
                // 撞 ux_idem(user_id, idem_key)：并发的重复提交，交给用例层回查首次结果
                return false;
            }
            throw ex;
        }
    }

    /**
     * 判断是不是唯一键冲突。
     *
     * <p>只能按消息/类型名判：SQLite 的错误码 19 不被 Spring 的错误码映射识别，MyBatis 会把
     * {@code SQLITE_CONSTRAINT_UNIQUE} 包成 {@code UncategorizedSQLException}；而 {@code sqlite-jdbc}
     * 又是 {@code runtimeOnly}，这里 import 不到 {@code org.sqlite.SQLiteException}。
     * 两种特征都认，任一命中即认为是唯一键冲突。
     */
    private static boolean isUniqueViolation(Throwable ex) {
        for (Throwable cur = ex; cur != null; cur = cur.getCause()) {
            String message = cur.getMessage();
            if (message != null && message.contains("UNIQUE constraint failed")) {
                return true;
            }
            if (cur.getClass().getName().contains("DuplicateKey")) {
                return true;
            }
            if (cur.getCause() == cur) {
                break;
            }
        }
        return false;
    }
}
