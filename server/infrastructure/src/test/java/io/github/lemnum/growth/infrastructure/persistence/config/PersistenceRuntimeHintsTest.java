package io.github.lemnum.growth.infrastructure.persistence.config;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.lemnum.growth.application.model.Views;

import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.aot.hint.JdkProxyHint;
import org.springframework.aot.hint.RuntimeHints;
import org.springframework.aot.hint.TypeReference;

/**
 * {@link PersistenceRuntimeHints} 的完整性守卫。
 *
 * <p>这条测试的来历是 native 上线的真实事故：注册邀请功能新增了
 * {@code RegistrationInviteMapper} / {@code RegistrationInviteUseMapper}，
 * {@code MybatisPlusConfig} 补了（不补 JVM 都起不来），但 {@code PersistenceRuntimeHints}
 * 的数组漏了——<b>JVM 模式完全看不出问题</b>（动态代理是运行期生成的），
 * 只有 native 二进制启动时才炸：
 * <pre>
 * MissingReflectionRegistrationUtils.reportProxyAccess
 *   RegistrationInviteMapper
 * </pre>
 *
 * <p>这个类自己的注释写着"新增实体或 Mapper 时在下面的数组里各补一行"，
 * 但注释不会失败，测试会。所以这里不信任人眼，直接拿包里的接口清单去对。
 */
class PersistenceRuntimeHintsTest {

    private static final String MAPPER_PACKAGE = "io.github.lemnum.growth.infrastructure.persistence.mapper";

    @Test
    @DisplayName("mapper 包下每个接口都登记了 JDK 代理，一个都不能漏")
    void everyMapperIsRegistered() throws Exception {
        Set<Class<?>> mappers = scanMapperInterfaces();

        // 扫描本身要能扫到东西，否则这条断言会在"包路径写错"时假装通过
        assertThat(mappers).isNotEmpty();

        RuntimeHints hints = new RuntimeHints();
        new PersistenceRuntimeHints().registerHints(hints, getClass().getClassLoader());

        // TypeReference 只给类名（不是 Class），所以按名字加载回来再比对
        Set<Class<?>> registered = new HashSet<>();
        for (JdkProxyHint hint : hints.proxies().jdkProxyHints().toList()) {
            for (TypeReference ref : hint.getProxiedInterfaces()) {
                registered.add(Class.forName(ref.getName(), false, getClass().getClassLoader()));
            }
        }

        assertThat(registered)
                .as("这些 Mapper 没在 PersistenceRuntimeHints.MAPPERS 里登记，native 启动会失败")
                .containsExactlyInAnyOrderElementsOf(mappers);
    }

    @Test
    @DisplayName("Views 里每个 record 都登记了反射，MyBatis 构造与 Jackson 序列化才走得通")
    void everyViewRecordIsRegistered() {
        RuntimeHints hints = new RuntimeHints();
        new PersistenceRuntimeHints().registerHints(hints, getClass().getClassLoader());

        for (Class<?> nested : Views.class.getDeclaredClasses()) {
            if (!nested.isRecord()) {
                continue;
            }
            assertThat(hints.reflection().getTypeHint(TypeReference.of(nested)))
                    .as("%s 没登记反射：native 下 MyBatis 构造它会抛 NoSuchMethodException",
                            nested.getSimpleName())
                    .isNotNull();
        }
    }

    private static Set<Class<?>> scanMapperInterfaces() throws Exception {
        ClassLoader loader = PersistenceRuntimeHintsTest.class.getClassLoader();
        String resourcePath = MAPPER_PACKAGE.replace('.', '/');
        Enumeration<URL> urls = loader.getResources(resourcePath);

        Set<Class<?>> result = new TreeSet<>((a, b) -> a.getName().compareTo(b.getName()));
        while (urls.hasMoreElements()) {
            URL url = urls.nextElement();
            // 只在目录形态下扫（测试运行时是 build/classes/java/main）
            if (!"file".equals(url.getProtocol())) {
                continue;
            }
            Path dir = Paths.get(url.toURI());
            try (Stream<Path> files = Files.list(dir)) {
                for (Path file : files.toList()) {
                    String name = file.getFileName().toString();
                    if (!name.endsWith(".class") || name.contains("$")) {
                        continue;
                    }
                    String className = MAPPER_PACKAGE + "."
                            + name.substring(0, name.length() - ".class".length());
                    Class<?> type = Class.forName(className, false, loader);
                    if (type.isInterface()) {
                        result.add(type);
                    }
                }
            }
        }
        return result;
    }
}
