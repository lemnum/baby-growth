package io.github.lemnum.growth.infrastructure.persistence.store;

import io.github.lemnum.growth.application.model.Views.RegistrationInviteView;
import io.github.lemnum.growth.application.port.RegistrationInviteStore;
import io.github.lemnum.growth.infrastructure.persistence.entity.RegistrationInvite;
import io.github.lemnum.growth.infrastructure.persistence.entity.RegistrationInviteUse;
import io.github.lemnum.growth.infrastructure.persistence.mapper.RegistrationInviteMapper;
import io.github.lemnum.growth.infrastructure.persistence.mapper.RegistrationInviteUseMapper;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * {@link RegistrationInviteStore} 的 MyBatis 实现。
 *
 * <p>这一层只做搬运，不含"能不能用"的判断：判定顺序留在用例层，
 * 否则同一条规则会在服务里和仓储里各写一遍，改一处漏一处。
 */
@Component
public class RegistrationInviteStoreImpl implements RegistrationInviteStore {

    private final RegistrationInviteMapper mapper;
    private final RegistrationInviteUseMapper useMapper;

    public RegistrationInviteStoreImpl(RegistrationInviteMapper mapper,
                                       RegistrationInviteUseMapper useMapper) {
        this.mapper = mapper;
        this.useMapper = useMapper;
    }

    @Override
    public long create(String code, String channel, String targetValue,
                       int maxUses, long expireAt, long createdBy, long now) {
        RegistrationInvite entity = RegistrationInvite.of(code, channel, targetValue,
                maxUses, expireAt, createdBy, now);
        mapper.insert(entity);
        return entity.getId();
    }

    @Override
    public Optional<RegistrationInviteView> findByCode(String code, long now) {
        return Optional.ofNullable(mapper.findByCode(code, now));
    }

    @Override
    public Optional<RegistrationInviteView> findById(long id, long now) {
        return Optional.ofNullable(mapper.findById(id, now));
    }

    @Override
    public Optional<RegistrationInviteView> findUsableByTarget(String channel, String target, long now) {
        return Optional.ofNullable(mapper.findUsableByTarget(channel, target, now));
    }

    @Override
    public List<RegistrationInviteView> list(long now, int limit) {
        return mapper.list(now, limit);
    }

    @Override
    public boolean revoke(long id, long now) {
        return mapper.revoke(id, now) == 1;
    }

    @Override
    public boolean consume(long id, long userId, long now) {
        if (mapper.consume(id, now) != 1) {
            return false;
        }
        useMapper.insert(RegistrationInviteUse.of(id, userId, now));
        return true;
    }
}
