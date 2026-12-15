package io.github.lemnum.growth.infrastructure.persistence.mapper;

import org.apache.ibatis.annotations.Param;

/** {@code system_config} 只读 Mapper。配置由 V3 迁移初始化，改值属于运营动作。 */
public interface SystemConfigMapper {

    String findValue(@Param("key") String key);
}
