/**
 * 鸿蒙（HarmonyOS）专用构建入口。
 *
 * 为什么需要单独的 settings：
 *   官方 Kotlin 工具链不支持 ohosArm64 目标，鸿蒙产物必须用华为定制的 KBA 工具链
 *   （2.0.21-KBA-010）编译，而主工程用 Kotlin 2.1.21（Kuikly 2.11.0 的官方适配版本）。
 *   两套编译器无法共存于同一个 build，所以鸿蒙单独一份 settings + build 文件，
 *   主构建完全不受影响。
 *
 * 构建范围：client:ui:app 的整条依赖链（common + client），不含 server / app 壳。
 *
 * 用法：
 *   ./gradlew -c settings.ohos.gradle.kts :client:ui:app:linkDebugSharedOhosArm64
 *   ./gradlew -c settings.ohos.gradle.kts :client:ui:app:copyOhosArtifacts
 *
 * 前置：
 *   - 环境变量 OHOS_SDK_HOME 指向 OpenHarmony/HarmonyOS SDK 根目录（其下要有 native/）
 *   - 首次会下载约 580MB 的 KBA 原生工具链到 ~/.konan
 */
enableFeaturePreview("TYPESAFE_PROJECT_ACCESSORS")

pluginManagement {
    repositories {
        google()
        gradlePluginPortal()
        mavenCentral()
        maven { url = uri("https://mirrors.tencent.com/nexus/repository/maven-tencent/") }
        maven { url = uri("https://mirrors.tencent.com/nexus/repository/gradle-plugins/") }
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.PREFER_SETTINGS)
    repositories {
        google()
        mavenCentral()
        maven { url = uri("https://mirrors.tencent.com/nexus/repository/maven-tencent/") }
    }
}

rootProject.name = "baby-growth-ohos"

// 根工程与各模块都切到鸿蒙专用构建脚本
rootProject.buildFileName = "build.ohos.gradle.kts"

// client:ui:app 的依赖闭包，由内向外
val ohosModules = listOf(
    ":common:domain",
    ":common:foundation",
    ":common:shared",
    ":common:api",
    ":client:contract:data",
    ":client:contract:all",
    ":client:impl-data:network",
    ":client:impl-data:mock",
    ":client:composer",
    ":client:ui:theme",
    ":client:ui:components",
    ":client:ui:navigation",
    ":client:ui:feature:timeline",
    ":client:ui:app",
)

ohosModules.forEach { path ->
    include(path)
    project(path).buildFileName = "build.ohos.gradle.kts"
}
