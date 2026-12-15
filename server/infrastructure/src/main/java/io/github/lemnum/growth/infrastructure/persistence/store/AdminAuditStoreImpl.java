package io.github.lemnum.growth.infrastructure.persistence.store;

import io.github.lemnum.growth.application.model.Views.AdminAuditRow;
import io.github.lemnum.growth.application.port.AdminAuditStore;
import io.github.lemnum.growth.infrastructure.persistence.mapper.AdminAuditMapper;
import java.util.List;
import org.springframework.stereotype.Component;

/** {@link AdminAuditStore} 的实现：一次插入、一页查询。 */
@Component
public class AdminAuditStoreImpl implements AdminAuditStore {

    private final AdminAuditMapper mapper;

    public AdminAuditStoreImpl(AdminAuditMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public void log(long operatorId, String targetType, Long targetId, String action,
                    String beforeJson, String afterJson, long now) {
        mapper.insert(operatorId, targetType, targetId, action, beforeJson, afterJson, now);
    }

    @Override
    public List<AdminAuditRow> list(int offset, int limit) {
        return mapper.list(offset, limit);
    }

    @Override
    public long count() {
        return mapper.count();
    }
}
