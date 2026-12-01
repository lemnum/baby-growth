plugins {
    `java-library`
}

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(21)
    }
}

dependencies {
    // 只依赖用例层的端口，反向依赖禁止
    implementation(project(":server:application"))

    implementation(platform(libs.spring.boot.bom))

    // MyBatis-Plus：starter 自带 spring-boot-starter-jdbc、数据源自动装配，
    // 以及 mybatis-plus-spring-boot-native-image（3.5.17+，在 AOT 阶段注册
    // Mapper 代理、实体类、TypeHandler 和 mapper-locations 里 XML 的 native 资源条目）。
    implementation(platform(libs.mybatis.plus.bom))
    implementation(libs.mybatis.plus.spring.boot4.starter)
    // 分页 / 防全表更新等拦截器依赖 JSqlParser，3.5.9 起从 core 拆出，必须单独引
    implementation(libs.mybatis.plus.jsqlparser)

    // PostgreSQL 驱动只在运行期需要（编译期不出现 org.postgresql.*）
    runtimeOnly(libs.postgresql)

    testImplementation(libs.spring.boot.starter.test)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.withType<Test> {
    useJUnitPlatform()
}
