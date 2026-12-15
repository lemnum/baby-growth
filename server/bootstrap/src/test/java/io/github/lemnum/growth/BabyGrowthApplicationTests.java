package io.github.lemnum.growth;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.test.context.ActiveProfiles;

/**
 * 冒烟测试：Spring 容器能装配起来（含数据源、MyBatis-Plus、Mapper 扫描）。
 *
 * <p>用 {@code test} profile 走内存 H2，不依赖本机 PostgreSQL。
 */
@SpringBootTest
@ActiveProfiles("test")
class BabyGrowthApplicationTests {

    @Autowired
    private ApplicationContext context;

    @Test
    void contextLoads() {
        assertThat(context.containsBean("healthController")).isTrue();
        assertThat(context.containsBean("familyMapper")).isTrue();
        assertThat(context.containsBean("mybatisPlusInterceptor")).isTrue();
    }
}
