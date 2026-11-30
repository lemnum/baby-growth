/**
 * shared 模块的鸿蒙构建脚本（由 settings.ohos.gradle.kts 挂载）。
 *
 * 与主构建（build.gradle.kts）的区别：
 *   1. 只有一个目标 ohosArm64（主构建里是 android + js + apple）；
 *   2. Kuikly 依赖换成带 -ohos 后缀的构件（用 Kotlin 2.0.21 编译，配 KBA 工具链）；
 *   3. 不引 kotlinx-coroutines —— 官方发行版没有 ohosArm64 变体，Kuikly 的
 *      core-ohos 本身也不依赖它。鸿蒙侧要协程时用 Kuikly compose 自带的那套。
 */
plugins {
    kotlin("multiplatform")
    id("com.google.devtools.ksp")
}

kotlin {
    ohosArm64 {
        binaries {
            // Kuikly 的 C 入口 initKuikly 是 @CName 导出的，宿主通过 NAPI 调它，
            // 所以这里必须产出动态库（libshared.so）。
            sharedLib()
        }
    }

    sourceSets {
        val commonMain by getting {
            dependencies {
                api(projects.common.foundation)
                api(libs.kuikly.ohos.core)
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
 * 用法：./gradlew -c settings.ohos.gradle.kts :common:shared:copyOhosArtifacts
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

