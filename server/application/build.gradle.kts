plugins {
    `java-library`
}

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(21)
    }
}

dependencies {
    // 用例层只需要 Spring 容器能力，不引 Web、不引数据库
    implementation(platform(libs.spring.boot.bom))
    implementation(libs.spring.boot.starter)
    // 事务边界在用例层：只引 spring-tx（声明式事务的注解与语义），不引 JDBC
    implementation(libs.spring.tx)

    // 跨端共享的领域模型与 HTTP 契约（Kotlin/Multiplatform 模块的 jvm 变体，Java 可直接消费）
    implementation(project(":common:domain"))
    implementation(project(":common:api"))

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
