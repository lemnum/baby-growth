# 宝宝成长日记 · 跨端与后端

一个仓库装两件事：**Kuikly 跨端客户端**（`app/` + `common/`）和 **Spring Boot 后端**（`server/`）。
目录分层对齐 SortRss：`app / common / server` 二级目录、单向依赖、版本集中在 `gradle/libs.versions.toml`。

> 原生微信小程序是**另一个独立仓库**：`../miniprogram`。本仓库不含小程序前端代码。

## 目录结构

```
baby-growth/
├── app/                         各平台宿主壳工程
│   ├── androidApp/              Gradle 模块，Android 宿主（稳定）
│   ├── h5App/                   Gradle 模块，H5 宿主（Beta）
│   ├── miniApp/                 Gradle 模块，Kuikly 小程序宿主（Beta，dist 为壳工程）
│   ├── iosApp/                  Xcode 工程（稳定，需 macOS）
│   ├── ohosApp/                 DevEco 工程（稳定，需 DevEco Studio）
│   └── macApp/                  Xcode 工程（Alpha，需 macOS）
├── common/
│   ├── shared/                  Kuikly 页面与业务逻辑
│   └── foundation/              纯 Kotlin 常量与工具
├── server/                      Spring Boot 后端（四层）
│   ├── bootstrap/               启动类、application.yml、集成测试
│   ├── adaptor/                 Controller（HTTP 入站适配）
│   ├── application/             用例与端口定义
│   └── infrastructure/          持久化与外部服务实现
├── docs/                        设计文档、API 契约
├── ai_agents/                   非项目文件（已 gitignore）
├── gradle/libs.versions.toml    版本唯一来源
└── settings.gradle.kts
```

## 环境要求

- **JDK 21**（后端 Kotlin/JVM 与 Spring Boot 4.2 都用 21；Kuikly / AGP 8.7 在 JDK 21 下已验证可构建）
- Android SDK：compileSdk 34、build-tools 34
- Node.js 18+（H5 / 小程序打包）
- iOS / 鸿蒙 / macOS 需各自原生工具链

## 常用命令

```bash
# 后端启动（http://localhost:8080/api/health）
./gradlew :server:bootstrap:bootRun

# 后端测试
./gradlew :server:bootstrap:test

# Android 调试包
./gradlew :app:androidApp:assembleDebug

# H5 开发服务器
./gradlew :app:h5App:jsBrowserDevelopmentRun

# Kuikly 小程序：产物在 app/miniApp/dist，用微信开发者工具打开该目录
./gradlew :app:miniApp:syncBundleToDist

# 鸿蒙：编 Kotlin 侧（libshared.so）并同步到 app/ohosApp
# 需先设置 OHOS_SDK_HOME 与 JDK 17，详见 app/ohosApp/README.md
./gradlew -c settings.ohos.gradle.kts :common:shared:copyOhosArtifacts

# 全量构建
./gradlew build
```

## 平台支持状态

| 平台 | 模块 | 成熟度 | 在 Windows 上可构建 |
|---|---|---|---|
| Android | `app/androidApp` | 正式稳定 | ✅ 已实机运行 |
| iOS | `app/iosApp` | 正式稳定 | ❌ 需 macOS + Xcode |
| HarmonyOS | `app/ohosApp` | 正式稳定 | ✅ Kotlin 侧已验证（.so 可编）；打包 hap 需 DevEco |
| Web (H5) | `app/h5App` | Beta | ✅ |
| 微信小程序（Kuikly） | `app/miniApp` | Beta | ✅ |
| macOS | `app/macApp` | Alpha | ❌ 需 macOS + Xcode |
| 后端 | `server/*` | — | ✅ |

## 关键版本

| 项 | 版本 |
|---|---|
| Kuikly | `2.11.0-2.1.21` |
| Kotlin | `2.1.21` |
| AGP | `8.7.3` |
| Gradle | `8.14.3` |
| Spring Boot | `4.2.0` |
| JDK | `21` |

全部集中在 `gradle/libs.versions.toml`，模块里不写死版本号。

**后端是 Kotlin**：`server/*` 四个模块都应用 `kotlin.jvm` + `kotlin.spring` 插件，源码在
`src/main/kotlin`。Kotlin 版本与 Kuikly 共用 `2.1.21`（同一构建只能有一个 KGP），而 Spring Boot 4.2
的 BOM 会把 `kotlin-stdlib` 管到 2.4.21，所以各模块显式写了 `implementation(kotlin("stdlib"))` 把它压回编译器版本。

**鸿蒙例外**：官方 Kotlin 不支持 `ohosArm64`，鸿蒙这条链单独使用华为定制工具链
`2.0.21-KBA-010` + Kuikly `-ohos` 构件（`2.11.0-2.0.21-ohos`），通过
`settings.ohos.gradle.kts` 触发，与主构建互不干扰。两者版本都记在
`libs.versions.toml` 的“鸿蒙”分组里。

> Kuikly 2.5.0 之后的构件不在 Maven Central，`settings.gradle.kts` 已加入腾讯 Maven 仓库。

## 新增一个 Kuikly 页面

1. 在 `common/shared/src/commonMain/kotlin/com/babygrowth/shared/pages/` 下新建类，继承 `Pager`；
2. 加 `@Page("页面名")` 注解，页面名全局唯一；
3. 壳工程用同名 `pageName` 打开：`KuiklyRenderActivity.start(context, "页面名", JSONObject())`。

## 新增一个后端接口

从外到内加三处，不要跨层：

1. `server/application` — 定义用例接口与出参 DTO；
2. `server/infrastructure` — 实现 application 声明的端口（数据库、外部服务）；
3. `server/adaptor` — 写 Controller，调用 application 的用例。

`server/bootstrap` 只负责装配，不放业务代码。
