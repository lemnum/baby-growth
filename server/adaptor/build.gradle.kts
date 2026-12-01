plugins {
    `java-library`
}

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(21)
    }
}

dependencies {
    // 适配层依赖用例层的端口，反向依赖禁止
    implementation(project(":server:application"))

    implementation(platform(libs.spring.boot.bom))
    implementation(libs.spring.boot.starter.web)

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
