plugins {
    `java-library`
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.spring)
}

kotlin {
    jvmToolchain(21)
}

/**
 * Spring Boot 4.2 的 BOM 把 Kotlin 管到 2.4.21，而整个工程被 Kuikly 锁在 2.1.21
 * （同一个 Gradle 构建里只能有一个 KGP）。platform 的版本约束优先于普通依赖声明，
 * 只写 implementation(kotlin("stdlib")) 仍会解析到 2.4.21，2.1.21 的编译器读到
 * 2.4 的元数据会直接报 "Module was compiled with an incompatible version of Kotlin"，
 * 所以必须 force 压回编译器版本。
 */
configurations.configureEach {
    resolutionStrategy.force("org.jetbrains.kotlin:kotlin-stdlib:${libs.versions.kotlinVersion.get()}")
}

dependencies {
    // 用例层只需要 Spring 容器能力，不引 Web、不引数据库
    implementation(platform(libs.spring.boot.bom))
    implementation(libs.spring.boot.starter)
    implementation(kotlin("stdlib"))

    testImplementation(libs.spring.boot.starter.test)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.withType<Test> {
    useJUnitPlatform()
}
