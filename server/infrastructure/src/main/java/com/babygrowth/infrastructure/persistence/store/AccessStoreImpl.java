package com.babygrowth.infrastructure.persistence.store;

import com.babygrowth.application.auth.AccessContext;
import com.babygrowth.application.port.AccessStore;
import com.babygrowth.infrastructure.persistence.mapper.AccessMapper;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * {@link AccessStore} 的 MyBatis 实现：三条只读查询拼一个快照。
 *
 * <p>不做缓存、不判断"他是不是超管所以不用查权限"：缓存会带来失效问题（改了角色要等下次请求），
 * 而超管短路的判断在 {@code AccessPolicy} 里做，仓储层只负责如实搬运数据。
 * 三次本地索引查找在 SQLite 上是微秒级，一次请求只做一次。
 */
@Component
public class AccessStoreImpl implements AccessStore {

    private final AccessMapper mapper;

    public AccessStoreImpl(AccessMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public AccessContext load(long userId) {
        Integer superFlag = mapper.findSuperFlag(userId);
        return new AccessContext(userId,
                superFlag != null && superFlag > 0,
                Set.copyOf(mapper.findRoleCodes(userId)),
                Set.copyOf(mapper.findPermCodes(userId)));
    }
}
