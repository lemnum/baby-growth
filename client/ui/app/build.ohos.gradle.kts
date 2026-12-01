/**
 * client:ui:app 模块的鸿蒙构建脚本（由 settings.ohos.gradle.kts 挂载）。
 *
 * 独立一份的原因：鸿蒙必须用华为 KBA 工具链（Kotlin 2.0.21-KBA-010）编译，
 * 与主构建的 Kotlin 2.1.21 无法共存于同一个 build。
 */
plugins {
    kotlin("multiplatform")
    id("com.google.devtools.ksp")
}

kotlin {
    ohosArm64 {
        binaries {
            // 产物名保持 shared：宿主 CMake / NAPI 已按 libshared.so 链接
            sharedLib {
                baseName = "shared"
            }
        }
    }

    sourceSets {
        val commonMain by getting {
            dependencies {
                api(projects.client.contract.all)
                api(projects.client.ui.components)
                api(projects.client.ui.navigation)
                api(projects.client.ui.theme)
                api(projects.client.ui.feature.timeline)
                implementation(projects.client.composer)
                api(projects.common.foundation)
                api(libs.kuikly.ohos.core)
                api(libs.kuikly.ohos.compose)
                api(libs.kuikly.ohos.annotations)
            }
        }
    }
}

// KSP 扫描 @Page 注解，生成鸿蒙入口（含 initKuikly 与页面路由注册）。
dependencies {
    add("kspOhosArm64", libs.kuikly.ohos.ksp)
}

/**
 * 把鸿蒙产物同步到宿主工程，等价于官方 demo 里 2.0_ohos_demo_build.sh 的 copy 步骤：
 *   libshared.so      -> app/ohosApp/entry/libs/arm64-v8a/
 *   libshared_api.h   -> app/ohosApp/entry/src/main/cpp/thirdparty/biz_entry/
 *
 * 产物名沿用 shared：宿主工程的 CMakeLists 与 NAPI 代码已按 libshared.so 链接，改名字要连带改宿主。
 *
 * 用法：./gradlew -c settings.ohos.gradle.kts :client:ui:app:copyOhosArtifacts
 */
val ohosBinDir = layout.buildDirectory.dir("bin/ohosArm64/debugShared")
val ohosHostEntry = rootProject.layout.projectDirectory.dir("app/ohosApp/entry")

val copyOhosLib by tasks.registering(Copy::class) {
    group = "kuikly"
    description = "拷贝 libshared.so 到宿主工程 entry/libs/arm64-v8a"
    dependsOn("linkDebugSharedOhosArm64")
    from(ohosBinDir) {
        include("libshared.so")
    }
    into(ohosHostEntry.dir("libs/arm64-v8a"))
}

val copyOhosHeader by tasks.registering(Copy::class) {
    group = "kuikly"
    description = "拷贝 libshared_api.h 到宿主的 NAPI 头文件目录"
    dependsOn("linkDebugSharedOhosArm64")
    from(ohosBinDir) {
        include("libshared_api.h")
    }
    into(ohosHostEntry.dir("src/main/cpp/thirdparty/biz_entry"))
}

tasks.register("copyOhosArtifacts") {
    group = "kuikly"
    description = "把 ohosArm64 产物同步到 app/ohosApp 宿主工程"
    dependsOn(copyOhosLib, copyOhosHeader)
}
