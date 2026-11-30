/**
 * 鸿蒙构建的根脚本（由 settings.ohos.gradle.kts 挂载）。
 *
 * 只声明插件版本、不 apply，具体在模块的 build.ohos.gradle.kts 中应用。
 * 注意：这里的 Kotlin 版本是 KBA 定制版，不能用 libs.versions.toml 里的 2.1.21。
 */
plugins {
    kotlin("multiplatform") version "2.0.21-KBA-010" apply false
    id("com.google.devtools.ksp") version "2.0.21-1.0.27" apply false
}
