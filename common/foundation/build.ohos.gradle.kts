/**
 * foundation 模块的鸿蒙构建脚本（由 settings.ohos.gradle.kts 挂载）。
 *
 * 只声明 ohosArm64 一个目标：AppConfig 是纯 Kotlin 常量，天然跨端，
 * 鸿蒙侧直接复用同一份源码，不复制、不分支。
 */
plugins {
    kotlin("multiplatform")
}

kotlin {
    ohosArm64()

    sourceSets {
        val commonMain by getting
        val commonTest by getting {
            dependencies {
                implementation(kotlin("test"))
            }
        }
    }
}
