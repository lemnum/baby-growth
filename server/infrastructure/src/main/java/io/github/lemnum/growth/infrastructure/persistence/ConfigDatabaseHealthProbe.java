package io.github.lemnum.growth.infrastructure.persistence;

import io.github.lemnum.growth.application.port.DatabaseHealthPort;
import io.github.lemnum.growth.infrastructure.persistence.mapper.SystemConfigMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 数据库探活：查一条配置，顺带验证「Mapper 代理 + SQL 解析 + 数据源」整条链路。
 *
 * <p>不用 {@code SELECT 1}：那走的是 JDBC 直连，探不出 MyBatis 层的问题，
 * 而 native 镜像与 SQLite 驱动最容易出问题的正是这一段。
 *
 * <p>失败只返回 false + WARN，不抛异常：健康检查接口本身不该 500。
 */
@Component
public class ConfigDatabaseHealthProbe implements DatabaseHealthPort {

    private static final Logger log = LoggerFactory.getLogger(ConfigDatabaseHealthProbe.class);

    private final SystemConfigMapper configMapper;

    public ConfigDatabaseHealthProbe(SystemConfigMapper configMapper) {
        this.configMapper = configMapper;
    }

    @Override
    public boolean databaseReachable() {
        try {
            return configMapper.findValue("registration_open") != null;
        } catch (RuntimeException ex) {
            log.warn("数据库探活失败：{}", ex.getMessage());
            return false;
        }
    }
}
