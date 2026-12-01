package com.babygrowth.infrastructure.persistence;

import com.babygrowth.application.port.DatabaseHealthPort;
import com.babygrowth.infrastructure.persistence.mapper.FamilyMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * {@link DatabaseHealthPort} 的 MyBatis-Plus 实现：跑一条 {@code SELECT COUNT(*)} 完成往返。
 *
 * <p>为什么不用 {@code SELECT 1}：走 Mapper 才能顺带验证「Mapper 代理 + 语句解析 + 数据源」
 * 整条链路是通的——native 镜像里最容易出问题的正是这一段。
 *
 * <p>探活失败不抛异常，只返回 false + WARN 日志：健康检查接口本身不应该 500。
 */
@Component
public class FamilyDatabaseHealthProbe implements DatabaseHealthPort {

    private static final Logger log = LoggerFactory.getLogger(FamilyDatabaseHealthProbe.class);

    private final FamilyMapper familyMapper;

    public FamilyDatabaseHealthProbe(FamilyMapper familyMapper) {
        this.familyMapper = familyMapper;
    }

    @Override
    public boolean databaseReachable() {
        try {
            familyMapper.selectCount(null);
            return true;
        } catch (RuntimeException ex) {
            log.warn("数据库探活失败：{}", ex.getMessage());
            return false;
        }
    }
}
