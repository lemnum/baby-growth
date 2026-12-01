plugins {
    `java-library`
}

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(21)
    }
}

dependencies {
    implementation(project(":server:application"))

    implementation(platform(libs.spring.boot.bom))
    implementation(libs.spring.boot.starter)

    // P0 建表后再打开：PostgreSQL 驱动 + Spring Data JPA
    // runtimeOnly(libs.postgresql)
    // implementation(libs.spring.boot.starter.data.jpa)

    testImplementation(libs.spring.boot.starter.test)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.withType<Test> {
    useJUnitPlatform()
}
