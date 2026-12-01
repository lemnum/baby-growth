/**
 * client:composer 模块的鸿蒙构建脚本（由 settings.ohos.gradle.kts 挂载）。
 *
 * 独立一份的原因：鸿蒙必须用华为 KBA 工具链（Kotlin 2.0.21-KBA-010）编译，
 * 与主构建的 Kotlin 2.1.21 无法共存于同一个 build。
 */
plugins {
    kotlin("multiplatform")
}

kotlin {
    ohosArm64()
    sourceSets {
        val commonMain by getting {
            dependencies {
                api(projects.client.contract.all)
                api(project(":client:impl-data:network"))
                api(project(":client:impl-data:mock"))
            }
        }
    }
}
