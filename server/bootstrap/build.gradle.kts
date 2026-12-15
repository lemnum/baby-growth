import org.graalvm.buildtools.gradle.tasks.BuildNativeImageTask

plugins {
    java
    alias(libs.plugins.spring.boot)
    // Spring Boot 4 起 AOT 拆成独立插件（processAot），它和 spring-boot 插件同构件、无独立版本号
    id("org.springframework.boot.aot")
    // GraalVM Native Image：注册 nativeCompile，并把 AOT 产物接进镜像类路径
    alias(libs.plugins.graalvm.native)
}

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(21)
    }
}

// AOT 产物：SpringBootAotPlugin 建了一个叫 aot 的 source set，里面就是预生成的
// __BeanDefinitions / __ApplicationContextInitializer 和 META-INF/native-image 下的
// reachability-metadata.json。Boot 原本会在应用 GraalVM 插件时自动把它挂到 native
// 二进制上（NativeImagePluginAction#configureMainNativeBinaryClasspath），但在这套组合
// （Boot 4.2.0 + native-build-tools 1.1.20）实测没生效，所以下面手动挂同一条 classpath。
val aotRuntimeClasspath = sourceSets.getByName("aot").runtimeClasspath

dependencies {
    implementation(project(":server:adaptor"))
    implementation(project(":server:application"))
    implementation(project(":server:infrastructure"))

    implementation(platform(libs.spring.boot.bom))
    implementation(libs.spring.boot.starter)

    // 运行时：SQLite 驱动 + Flyway。迁移脚本在 infrastructure 的 classpath:db/migration 下，
    // 由 Flyway 在启动时按 V1/V2/V3 顺序执行。
    runtimeOnly(libs.sqlite.jdbc)
    implementation(libs.spring.boot.flyway)
    runtimeOnly(libs.flyway.core)

    testImplementation(libs.spring.boot.starter.test)
    // 集成测试要直接调用 Mapper / Controller API（implementation 依赖不外泄，这里显式补一份）
    testImplementation(libs.spring.boot.starter.web)
    testImplementation(platform(libs.mybatis.plus.bom))
    testImplementation(libs.mybatis.plus.spring.boot4.starter)
    testImplementation(libs.mybatis.plus.jsqlparser)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.withType<Test> {
    useJUnitPlatform()
}

// ---------------------------------------------------------------------------
// GraalVM Native Image
//
// 1) AOT 必须自己接进镜像：
//    官方文档说「应用了 natvie-build-tools 插件后 Boot 会自动跑 AOT」，但实测这套组合
//    （Boot 4.2.0 + native-build-tools 1.1.20）没有连上：nativeCompile 的依赖链里没有
//    processAot，镜像能编出来，一启动却报 ClassNotFoundException:
//    org.springframework.boot.webmvc.WebMvcWebApplicationTypeDeducer。
//    所以这里把 aotClasses（预生成的 __BeanDefinitions / __ApplicationContextInitializer）
//    和 processAotResources（META-INF/native-image 下的 reachability-metadata.json）
//    手动挂进 native 的 classpath。
//
// 2) 用哪个 JDK 编镜像由插件自己决定，顺序是：
//    java.toolchain 解析到 GraalVM → 用它；否则看 GRAALVM_HOME；都没有就报 native-image not found。
//    本机同时装了普通 Oracle JDK 21 和多个 GraalVM，Gradle 把它们都识别成 vendor=Oracle，
//    靠 vendor 区分不开，所以本地必须显式指定（而且要是 25，21 的 native-image 不认新版
//    reachability-metadata schema）：
//      GRAALVM_HOME="C:/Program Files/Java/graalvm-25.2.4+7.1" \
//        ./gradlew :server:bootstrap:nativeCompile
//    普通构建 / 测试完全不需要 GraalVM。
// ---------------------------------------------------------------------------
graalvmNative {
    binaries {
        named("main") {
            imageName.set("baby-growth-server")
            mainClass.set("io.github.lemnum.growth.BabyGrowthApplication")
            // AOT 产物（类 + native-image hints）必须进镜像类路径
            classpath(aotRuntimeClasspath)
            // --no-fallback：缺反射/资源提示时直接编译失败，而不是悄悄退回 JVM 模式掩盖问题
            buildArgs.addAll("--no-fallback", "-H:+ReportExceptionStackTraces")
        }
    }
}

tasks.withType<BuildNativeImageTask>().configureEach {
    dependsOn("aotClasses")
}
