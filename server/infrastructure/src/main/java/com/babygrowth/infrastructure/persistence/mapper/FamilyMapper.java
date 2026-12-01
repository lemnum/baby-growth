package com.babygrowth.infrastructure.persistence.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.babygrowth.infrastructure.persistence.entity.FamilyEntity;
import java.util.List;
import org.apache.ibatis.annotations.Param;

/**
 * 家庭表 Mapper。
 *
 * <p>单表 CRUD 由 {@link BaseMapper} 提供，不用写 SQL；复杂查询写在
 * {@code resources/mapper/FamilyMapper.xml}（native 镜像里这些 XML 会被
 * mybatis-plus-spring-boot-native-image 注册成资源，不会丢）。
 *
 * <p>Mapper 接口本身不加 {@code @Mapper}：统一由 {@code MybatisPlusConfig} 上的
 * {@code @MapperScan} 扫描，避免两套机制并存。
 */
public interface FamilyMapper extends BaseMapper<FamilyEntity> {

    /**
     * 按家庭名模糊查询（演示 XML 手写 SQL 在 native 镜像下同样可用）。
     *
     * @param keyword 关键字，调用方保证非空
     */
    List<FamilyEntity> selectByNameLike(@Param("keyword") String keyword);
}
