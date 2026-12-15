# iosApp — iOS 宿主工程

**状态：占位。Windows 上无法生成/构建 Xcode 工程，需在 macOS 上补齐。**

## 补齐步骤

1. macOS + Xcode 打开，新建 iOS App 工程，Bundle Identifier 用 `io.github.lemnum.growth`，最低版本 iOS 13.0。
2. 按 Kuikly 官方文档接入 iOS 渲染器：
   <https://kuikly.tds.qq.com/QuickStart/iOS.html>
3. 在 Xcode 的 Build Phases 中添加 Run Script，调用 Gradle 编译 `:client:ui:app` 的 iOS framework：
   ```bash
   cd "$SRCROOT/.."
   ./gradlew :client:ui:app:linkDebugFrameworkIosSimulatorArm64
   ```
4. Build Settings → User Script Sandboxing 设为 **No**（KMP 脚本需要写文件权限）。
5. 用 `KuiklyRenderViewController`（或 Kuikly 提供的容器）加载页面名 `home`。

## 说明

- `client:ui:app` 已声明 `iosX64` / `iosArm64` / `iosSimulatorArm64` 三个 target。
- 页面代码在 `client/ui/app/src/commonMain`，与 Android/H5/小程序完全共用。
- 未提交 Xcode 工程文件，避免在 Windows 上生成损坏的 `.pbxproj`。
