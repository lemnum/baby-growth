package com.babygrowth.infrastructure.persistence.config;

import com.baomidou.mybatisplus.core.handlers.MetaObjectHandler;
import java.time.LocalDateTime;
import org.apache.ibatis.reflection.MetaObject;
import org.springframework.stereotype.Component;

/**
 * 审计字段自动填充：插入时写 create_time / update_time，更新时只刷新 update_time。
 *
 * <p>用 {@code strictXxxFill} 而不是 {@code fillStrategy}：只有实体上标了
 * {@code @TableField(fill = ...)} 的字段才会被填，没标字段的表不会被误写。
 *
 * <p>时间统一由应用侧生成（LocalDateTime.now()），不依赖数据库默认值，好处是
 * 单测 / native 里时间可控，坏处是多实例部署要保证机器时钟同步（NTP）。
 */
@Component
public class AuditMetaObjectHandler implements MetaObjectHandler {

    private static final String CREATE_TIME = "createTime";
    private static final String UPDATE_TIME = "updateTime";

    @Override
    public void insertFill(MetaObject metaObject) {
        LocalDateTime now = LocalDateTime.now();
        strictInsertFill(metaObject, CREATE_TIME, LocalDateTime.class, now);
        strictInsertFill(metaObject, UPDATE_TIME, LocalDateTime.class, now);
    }

    @Override
    public void updateFill(MetaObject metaObject) {
        strictUpdateFill(metaObject, UPDATE_TIME, LocalDateTime.class, LocalDateTime.now());
    }
}
