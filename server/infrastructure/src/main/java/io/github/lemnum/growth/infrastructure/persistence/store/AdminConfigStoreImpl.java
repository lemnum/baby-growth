package io.github.lemnum.growth.infrastructure.persistence.store;

import io.github.lemnum.growth.application.model.Views.AdminConfigItem;
import io.github.lemnum.growth.application.port.AdminConfigStore;
import io.github.lemnum.growth.infrastructure.persistence.entity.AdminConfigData;
import io.github.lemnum.growth.infrastructure.persistence.mapper.AdminConfigMapper;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * {@link AdminConfigStore} 的实现。
 *
 * <p>{@code label} / {@code hint} 在这里留空（{@code null}），由用例层按白名单补齐：
 * 存储层不该知道"回收站保留天数该怎么向人解释"。
 */
@Component
public class AdminConfigStoreImpl implements AdminConfigStore {

    private final AdminConfigMapper mapper;

    public AdminConfigStoreImpl(AdminConfigMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public List<AdminConfigItem> list() {
        return mapper.list().stream().map(AdminConfigStoreImpl::toItem).toList();
    }

    @Override
    public Optional<AdminConfigItem> find(String key) {
        return Optional.ofNullable(mapper.find(key)).map(AdminConfigStoreImpl::toItem);
    }

    @Override
    public boolean upsert(String key, String value, String valueType, String remark,
                          Long operatorId, long now) {
        return mapper.upsert(key, value, valueType, remark, operatorId, now) > 0;
    }

    private static AdminConfigItem toItem(AdminConfigData d) {
        // label / hint / options 属于白名单文案，由 AdminConfigService 补齐，存储层不猜
        return new AdminConfigItem(d.key(), d.value(), d.valueType(), null, null, null,
                d.updatedBy(), d.updatedAt());
    }
}
