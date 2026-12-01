plugins {
    `java-library`
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.spring)
}

kotlin {
    jvmToolchain(21)
}

// stdlib 必须压回编译器版本，理由见 server/application/build.gradle.kts
val kotlinStdlibCoordinate = "org.jetbrains.kotlin:kotlin-stdlib:${libs.versions.kotlinVersion.get()}"

configurations.configureEach {
    resolutionStrategy.force(kotlinStdlibCoordinate)
}

dependencies {
    // 适配层依赖用例层的端口，反向依赖禁止
    implementation(project(":server:application"))

    implementation(platform(libs.spring.boot.bom))
    implementation(libs.spring.boot.starter.web)
    implementation(kotlin("stdlib"))

    testImplementation(libs.spring.boot.starter.test)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.withType<Test> {
    useJUnitPlatform()
}
