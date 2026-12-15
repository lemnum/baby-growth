import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.library)
    alias(libs.plugins.kuikly)
    alias(libs.plugins.ksp)
}

/**
 * UI 应用装配层：Kuikly 根页面与全部 @Page 页面都在这里。
 *
 * 为什么 @Page 集中在本模块而不是散落在各 feature 模块：
 * Kuikly 靠 KSP 扫描 @Page 生成页面入口，处理器需要按每个编译目标挂载。
 * 集中一处只需配置 7 个 ksp* 依赖；散开会让每个 feature 模块都重复一遍，
 * 且页面名（全局唯一）跨模块冲突时更难排查。
 */
kotlin {
    androidTarget {
        compilations.all {
            compileTaskProvider.configure {
                compilerOptions {
                    jvmTarget.set(JvmTarget.JVM_17)
                }
            }
        }
    }

    js(IR) {
        browser {
            webpackTask {
                outputFileName = "clientApp.js"
            }
        }
        binaries.executable()
    }

    iosX64()
    iosArm64()
    iosSimulatorArm64()
    macosX64()
    macosArm64()

    sourceSets {
        val commonMain by getting {
            dependencies {
                api(projects.client.contract.all)
                api(projects.client.ui.components)
                api(projects.client.ui.navigation)
                api(projects.client.ui.theme)
                api(projects.client.ui.feature.timeline)
                implementation(projects.client.composer)

                // 全局常量（应用名、API 基地址、页面名）在 foundation
                api(projects.common.foundation)

                api(libs.kuikly.core)
                api(libs.kuikly.compose)
                api(libs.kuikly.annotations)
                implementation(libs.kotlinx.coroutines.core)
            }
        }
        val commonTest by getting {
            dependencies {
                implementation(kotlin("test"))
            }
        }
    }
}

android {
    namespace = "io.github.lemnum.growth.client.ui.app"
    compileSdk = libs.versions.compileSdk.get().toInt()

    defaultConfig {
        minSdk = libs.versions.minSdk.get().toInt()
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    sourceSets["main"].manifest.srcFile("src/androidMain/AndroidManifest.xml")
}

// Kuikly 通过 KSP 扫描 @Page 注解并生成页面入口，每个目标都要挂上处理器。
dependencies {
    add("kspAndroid", libs.kuikly.ksp)
    add("kspJs", libs.kuikly.ksp)
    add("kspIosX64", libs.kuikly.ksp)
    add("kspIosArm64", libs.kuikly.ksp)
    add("kspIosSimulatorArm64", libs.kuikly.ksp)
    add("kspMacosX64", libs.kuikly.ksp)
    add("kspMacosArm64", libs.kuikly.ksp)
}
