package io.github.lemnum.growth.infrastructure.persistence.mapper;

import io.github.lemnum.growth.infrastructure.persistence.entity.IdempotencyKey;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Param;

/** {@code idempotency_key} Mapper。查 done 快照走 XML，写入用 BaseMapper。 */
public interface IdempotencyKeyMapper extends BaseMapper<IdempotencyKey> {

    /**
     * 取未过期的首次结果。返回 {@code result_json} 原文，由调用方解析。
     *
     * <p>过期的键不返回：等价于"这次可以重新执行"，过期记录由 `ix_idem_expire` 上的清理任务回收。
     */
    String findResultJson(@Param("userId") long userId,
                          @Param("idemKey") String idemKey,
                          @Param("now") long now);
}
