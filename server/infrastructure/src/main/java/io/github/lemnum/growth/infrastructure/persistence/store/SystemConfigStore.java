package io.github.lemnum.growth.infrastructure.persistence.store;

import io.github.lemnum.growth.application.port.SystemConfigPort;
import io.github.lemnum.growth.infrastructure.persistence.mapper.SystemConfigMapper;
import org.springframework.stereotype.Component;

/**
 * {@link SystemConfigPort} 的实现：一次主键查询，不做缓存。
 *
 * <p><b>刻意不缓存</b>：配置是运维随手改的（改完要立刻生效），缓存就得处理失效；
 * 而这条查询走的是主键索引，一天几千次也到不了需要优化的量级。
 * 谁要缓存，先拿出这条 SQL 的耗时数据。
 */
@Component
public class SystemConfigStore implements SystemConfigPort {

    private final SystemConfigMapper mapper;

    public SystemConfigStore(SystemConfigMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public String value(String key) {
        return mapper.findValue(key);
    }
}
