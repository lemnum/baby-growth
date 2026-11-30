import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.library)
    alias(libs.plugins.kuikly)
    alias(libs.plugins.ksp)
}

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
                outputFileName = "shared.js"
            }
        }
        binaries.executable()
    }

    // Apple 目标：Windows 上只声明，需 macOS + Xcode 构建。
    iosX64()
    iosArm64()
    iosSimulatorArm64()
    macosX64()
    macosArm64()

    sourceSets {
        val commonMain by getting {
            dependencies {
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
    namespace = "com.babygrowth.shared"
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
