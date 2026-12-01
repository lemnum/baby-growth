package com.babygrowth.infrastructure.persistence.config;

import com.babygrowth.infrastructure.persistence.entity.FamilyEntity;
import com.babygrowth.infrastructure.persistence.mapper.FamilyMapper;
import org.springframework.aot.hint.MemberCategory;
import org.springframework.aot.hint.RuntimeHints;
import org.springframework.aot.hint.RuntimeHintsRegistrar;

/**
 * native 镜像的反射 / 代理登记。
 *
 * <p>MyBatis-Plus 3.5.17 起自带 {@code mybatis-plus-spring-boot-native-image}，TypeHandler 和
 * {@code mapper-locations} 下的 XML 会被自动登记。但这个模块是靠 {@code MapperScannerConfigurer}
 * 找到 Mapper 的，而我们为了 native 启动能拿到 {@link org.mybatis.spring.SqlSessionTemplate}
 * 改成了在 {@code MybatisPlusConfig} 里显式 {@code @Bean} 注册，所以下面这些要自己补：
 * <ul>
 *   <li><b>JDK 动态代理</b>：Mapper 运行期是 {@code Proxy.newProxyInstance} 生成的代理类，
 *       不登记就会在启动时抛 "Could not create proxy class for ..."；</li>
 *   <li><b>实体反射</b>：MyBatis 用 Reflector 读写实体字段 / 构造器；</li>
 *   <li><b>Mapper 接口方法</b>：代理调用的目标方法需要可反射调用。</li>
 * </ul>
 *
 * <p><b>新增实体或 Mapper 时，在下面各补一行。</b>
 */
public class PersistenceRuntimeHints implements RuntimeHintsRegistrar {

    @Override
    public void registerHints(RuntimeHints hints, ClassLoader classLoader) {
        registerEntity(hints, FamilyEntity.class);

        registerMapper(hints, FamilyMapper.class);
    }

    private void registerEntity(RuntimeHints hints, Class<?> entityType) {
        hints.reflection().registerType(
                entityType,
                MemberCategory.INVOKE_DECLARED_CONSTRUCTORS,
                MemberCategory.INVOKE_PUBLIC_METHODS,
                MemberCategory.ACCESS_DECLARED_FIELDS);
    }

    private void registerMapper(RuntimeHints hints, Class<?> mapperType) {
        // Mapper 是 JDK 动态代理，代理类必须在构建期登记
        hints.proxies().registerJdkProxy(mapperType);
        hints.reflection().registerType(mapperType, MemberCategory.INVOKE_PUBLIC_METHODS);
    }
}
