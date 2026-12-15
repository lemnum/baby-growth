package io.github.lemnum.growth.infrastructure.persistence.mapper;

import io.github.lemnum.growth.infrastructure.persistence.entity.AdminConfigData;
import java.util.List;
import org.apache.ibatis.annotations.Param;

/**
 * {@code system_config} 读写 Mapper（管理端用）。
 *
 * <p>与只读的 {@code SystemConfigMapper} 并存：那个是给业务读配置的，这个只在
 * "管理员改配置"这一条路径上用。合成一个会让每个读配置的服务都拿到写方法——
 * 能改配置的入口越少越好。
 */
public interface AdminConfigMapper {

    List<AdminConfigData> list();

    AdminConfigData find(@Param("key") String key);

    /** 有则改值、无则插入。{@code remark} 只在插入时写，改值不覆盖它。 */
    int upsert(@Param("key") String key, @Param("value") String value,
               @Param("valueType") String valueType, @Param("remark") String remark,
               @Param("operatorId") Long operatorId, @Param("now") long now);
}
