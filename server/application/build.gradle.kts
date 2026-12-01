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

    // 跨端共享的领域模型与 HTTP 契约（Kotlin/Multiplatform 模块的 jvm 变体，Java 可直接消费）
    implementation(project(":common:domain"))
    implementation(project(":common:api"))

    testImplementation(libs.spring.boot.starter.test)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.withType<Test> {
    useJUnitPlatform()
}
