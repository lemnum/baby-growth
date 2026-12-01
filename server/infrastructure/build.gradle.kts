plugins {
    `java-library`
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.spring)
}

kotlin {
    jvmToolchain(21)
}

// stdlib 必须压回编译器版本，理由见 server/application/build.gradle.kts
configurations.configureEach {
    resolutionStrategy.force("org.jetbrains.kotlin:kotlin-stdlib:${libs.versions.kotlinVersion.get()}")
}

dependencies {
    implementation(project(":server:application"))

    implementation(platform(libs.spring.boot.bom))
    implementation(libs.spring.boot.starter)
    implementation(kotlin("stdlib"))

    // P0 建表后再打开：PostgreSQL 驱动 + Spring Data JPA
    // runtimeOnly(libs.postgresql)
    // implementation(libs.spring.boot.starter.data.jpa)

    testImplementation(libs.spring.boot.starter.test)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.withType<Test> {
    useJUnitPlatform()
}
