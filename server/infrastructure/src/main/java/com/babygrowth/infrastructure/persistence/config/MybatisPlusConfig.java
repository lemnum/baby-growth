package com.babygrowth.infrastructure.persistence.config;

import com.baomidou.mybatisplus.annotation.DbType;
import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.BlockAttackInnerInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.OptimisticLockerInnerInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.PaginationInnerInterceptor;
import com.babygrowth.infrastructure.persistence.mapper.FamilyMapper;
import org.mybatis.spring.SqlSessionTemplate;
import org.mybatis.spring.mapper.MapperFactoryBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.ImportRuntimeHints;

/**
 * MyBatis-Plus 装配。
 *
 * <p>三个拦截器都是「一次配好、全项目受益」的东西：
 * <ul>
 *   <li>分页：{@code selectPage} 才会生成 LIMIT/OFFSET，并用 {@code maxLimit} 兜住前端传 pageSize=999999；</li>
 *   <li>乐观锁：实体上有 {@code @Version} 字段时自动带上 {@code version = ?} 条件；</li>
 *   <li>防全表：UPDATE/DELETE 没写 WHERE 直接抛异常，避免手滑清库。</li>
 * </ul>
 *
 * <p>{@code proxyBeanMethods = false}：不生成 CGLIB 代理，native 镜像少一类反射注册。
 *
 * <p><b>为什么不用 {@code @MapperScan}</b>：AOT 会把扫描结果固化成
 * {@code MapperFactoryBean} 的 BeanDefinition，但那条路径只写 {@code mapperInterface} 和
 * {@code addToConfig}，不带 {@code sqlSessionTemplate}；native 镜像一启动就报
 * <pre>Property 'sqlSessionFactory' or 'sqlSessionTemplate' are required</pre>
 * 所以 Mapper 在这里显式声明成 {@code @Bean}，让 AOT 能把 {@link SqlSessionTemplate}
 * 作为依赖写进镜像。<b>新增 Mapper 时在这里补一个 @Bean。</b>
 *
 * <p>{@link ImportRuntimeHints}：MyBatis-Plus 3.5.17+ 的 native 模块已经登记了 Mapper 代理、
 * TypeHandler 和 mapper XML，业务实体再显式登记一次字段/构造器访问，防止后续加自定义
 * TypeHandler 或 resultMap 之后在 native 下静默拿不到字段。
 */
@Configuration(proxyBeanMethods = false)
@ImportRuntimeHints(PersistenceRuntimeHints.class)
public class MybatisPlusConfig {

    @Bean
    public MybatisPlusInterceptor mybatisPlusInterceptor() {
        PaginationInnerInterceptor pagination = new PaginationInnerInterceptor(DbType.POSTGRE_SQL);
        // 单页最多 100 条：家庭日记的流式接口不需要更大，也顺手防了刷接口
        pagination.setMaxLimit(100L);

        MybatisPlusInterceptor interceptor = new MybatisPlusInterceptor();
        interceptor.addInnerInterceptor(pagination);
        interceptor.addInnerInterceptor(new OptimisticLockerInnerInterceptor());
        interceptor.addInnerInterceptor(new BlockAttackInnerInterceptor());
        return interceptor;
    }

    /**
     * 家庭表 Mapper。
     *
     * <p>{@code addToConfig} 默认 true：MapperFactoryBean 初始化时会把这个接口注册进
     * MyBatis 的 Configuration，MyBatis-Plus 的 BaseMapper 方法就是在这一步注入的。
     */
    @Bean
    public MapperFactoryBean<FamilyMapper> familyMapper(SqlSessionTemplate sqlSessionTemplate) {
        MapperFactoryBean<FamilyMapper> mapper = new MapperFactoryBean<>(FamilyMapper.class);
        mapper.setSqlSessionTemplate(sqlSessionTemplate);
        return mapper;
    }
}
