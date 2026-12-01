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

    // 运行时是 SQLite 单文件库；驱动只出现在运行期，编译期代码不感知具体数据库
    runtimeOnly(libs.sqlite.jdbc)

    testImplementation(libs.spring.boot.starter.test)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.withType<Test> {
    useJUnitPlatform()
}

// 编译期保留方法参数名：Spring MVC 的 @PathVariable / @RequestParam 在不写显式名字时，
// 靠的就是 class 文件里的 MethodParameters（否则报 "Name for argument of type [long] not specified"）。
tasks.withType<JavaCompile>().configureEach {
    options.compilerArgs.add("-parameters")
}
