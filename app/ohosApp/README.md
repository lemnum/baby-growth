# ohosApp — HarmonyOS 宿主工程

**状态：占位。需用 DevEco Studio 生成工程骨架。**

## 环境要求

- DevEco Studio 5.1.0 及以上
- HarmonyOS SDK API 18 及以上
- 鸿蒙侧使用华为定制的 Kotlin 工具链（`KBA` 后缀），**不能用** 普通 Kotlin 2.1.21 编译 `ohosArm64`

## 补齐步骤

1. 用 DevEco Studio 新建 HarmonyOS App 工程（Stage 模型），Bundle Name 用 `com.babygrowth.daily`。
2. 按官方文档接入鸿蒙渲染器：
   <https://kuikly.tds.qq.com/QuickStart/harmony.html>
3. 鸿蒙侧产物由 `common:shared` 的 `ohosArm64` 目标产出 `.so`；该目标需要使用 Kuikly 鸿蒙工具链单独构建：
   <https://kuikly.tds.qq.com/DevGuide/harmony-dev.html>
4. 宿主的 ArkTS 页面中嵌入 Kuikly 容器组件，加载页面名 `home`。

## 说明

- 鸿蒙目标未写进 `common/shared/build.gradle.kts`，因为普通 Kotlin 工具链不支持 `ohosArm64`；接入时必须引入 Kuikly 的鸿蒙构建脚本。
- 不要为了「凑齐目标」强行加 `ohosArm64()`，会导致整个工程 sync 失败。
