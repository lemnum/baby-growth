# AGENTS.md — 宝宝成长日记（跨端 + 后端）

本仓库 = Kuikly 跨端客户端 + Spring Boot 后端。本文件是硬约束，改代码前必须先读。

原生微信小程序在**另一个独立仓库** `../miniprogram`，不要在本仓库里出现小程序前端代码。

## 1. 技术栈（版本不要随意升级）

| 项 | 版本 | 说明 |
|---|---|---|
| Kuikly | `2.11.0-2.1.21` | 版本号格式为 `<Kuikly 版本>-<Kotlin 版本>`，与 Kotlin 必须成对 |
| Kotlin | `2.1.21` | Kuikly 2.7.0 起固定使用 2.1.21 |
| AGP | `8.7.3` | 支持 compileSdk 34 |
| Gradle | `8.14.3` | Spring Boot 4.2 要求 >= 8.14；该版本同时兼容 AGP 8.7.3（已验证） |
| JDK | `21` | 后端 toolchain 21；Kuikly/AGP 在 JDK 21 下已验证可构建 |
| Spring Boot | `4.2.0` | 后端框架，Kotlin/JVM 21 |
| compileSdk / targetSdk | `34` | 本机只安装了 34+ 的 platform |
| minSdk | `24` | |

所有版本只在 `gradle/libs.versions.toml` 维护，模块里禁止写死版本号。

升级 Kuikly 时必须同时确认三件事：新版本已在腾讯 Maven 仓库发布、对应 Kotlin 版本、各端渲染器版本一致。

**Kotlin 版本是全工程共用的**：后端（`server/*`）也用 `2.1.21`，因为同一个 Gradle 构建里只能有一个
Kotlin Gradle 插件版本，不能为了 Spring Boot 单独升级。Spring Boot 4.2 的 BOM 会把 `kotlin-stdlib`
管到 2.4.21，所以各 server 模块显式声明 `implementation(kotlin("stdlib"))` 压回编译器版本——删掉这行会导致
stdlib 与编译器错配。

## 2. 目录约定（对齐 SortRss）

```
baby-growth/
├── app/                      平台宿主壳工程（androidApp / h5App / miniApp 是 Gradle 模块）
├── common/
│   ├── shared/               Kuikly 页面与业务逻辑（@Page 全部在这里）
│   └── foundation/           纯 Kotlin 常量/工具，不含 UI
├── server/                   Spring Boot 后端
│   ├── bootstrap/            启动类 + 配置 + 集成测试（只装配，无业务）
│   ├── adaptor/              Controller（HTTP 入站适配）
│   ├── application/          用例与端口定义
│   └── infrastructure/       持久化 / 外部服务实现
├── docs/                     设计文档与 API 契约
├── ai_agents/                非项目文件（已 gitignore）
└── gradle/libs.versions.toml 版本唯一来源
```

**客户端依赖方向**：`app:* → common:shared → common:foundation`，禁止反向依赖，禁止 app 之间互相依赖。

**后端依赖方向**：`bootstrap → adaptor / infrastructure`，`adaptor → application`，`infrastructure → application`。

- `application` 不依赖 Web，也不依赖数据库驱动；
- `adaptor` 不得依赖 `infrastructure`（要跨层就加 application 端口）；
- `application` / `adaptor` 不得反向依赖 `bootstrap`。

## 3. 代码归属规则

客户端：

- 只在 `common:shared` 里写 Kuikly 页面（`@Page`）。页面按业务分子包：`pages/home`、`pages/post`、`pages/growth`。
- `common:foundation` 只能放纯 Kotlin 代码（常量、日期计算、格式化），不得引用 Kuikly 或 Android API。
- 平台能力（图片加载、路由、线程、日志）通过 Kuikly 适配器在 `app:androidApp` 实现，不得在 shared 里写平台判断。
- 新增跨端依赖先加 `libs.versions.toml`，再用 `libs.xxx` 引用。

后端：

- Kotlin 代码，包名根为 `com.babygrowth`；分层包名与模块名一致（`com.babygrowth.application` 等）。
- 源码目录是 `src/main/kotlin`，不是 `src/main/java`；新模块必须应用 `kotlin.jvm` + `kotlin.spring` 两个插件。
- 分层职责写在 `server/README.md`（Kotlin 没有 `package-info.java` 这个载体，不要为了写文档造空类）。
- Controller 只做参数校验与 DTO 转换，业务写在 application。
- 事务边界在 application，不在 Controller。
- 数据库相关代码只能出现在 `infrastructure`。

## 4. 仓库边界

- 本仓库不包含小程序前端（WXML/WXSS）；小程序在 `../miniprogram`。
- 与小程序只通过 HTTP API 交互，不共享源码。
- API 基地址：后端 `server/bootstrap/src/main/resources/application.yml`；Kuikly 侧 `common/foundation/.../AppConfig.kt`。

## 5. 非项目文件

所有非项目相关文件（临时脚本、抓包数据、截图、调试日志、设计草稿）一律放 `ai_agents/` 对应子目录：

`docs/` `scripts/` `data/` `logs/` `temp/`

`ai_agents/` 已被 `.gitignore` 排除，不会进入版本库。

## 6. 构建与运行

```bash
# 后端
./gradlew :server:bootstrap:bootRun
./gradlew :server:bootstrap:test

# Android
./gradlew :app:androidApp:assembleDebug

# H5（Beta）
./gradlew :app:h5App:jsBrowserDevelopmentRun

# Kuikly 小程序（Beta）：产物在 app/miniApp/dist，用微信开发者工具打开该目录
./gradlew :app:miniApp:syncBundleToDist

# 鸿蒙：编 Kotlin 侧（libshared.so）并同步到 app/ohosApp
./gradlew -c settings.ohos.gradle.kts :common:shared:copyOhosArtifacts
```

iOS / macOS 在 Windows 上不能构建，只能在 Xcode 中打开 `app/iosApp`、`app/macApp`。

## 6.1 鸿蒙（HarmonyOS）的硬规则

鸿蒙这条链和主构建是**两套编译器**，不要混：

- 主构建用 Kotlin `2.1.21` + Kuikly `2.11.0-2.1.21`；
- 鸿蒙必须用华为定制工具链 `2.0.21-KBA-010` + Kuikly `2.11.0-2.0.21-ohos`，
  由 `settings.ohos.gradle.kts` 触发（该文件把 root 与模块的 buildFileName 指到
  `build.ohos.gradle.kts`）。

约束：

1. **不要**往 `common/shared/build.gradle.kts`（主构建）里加 `ohosArm64()` ——
   官方 Kotlin 不支持该目标，会让整个工程 sync 失败。
2. 鸿蒙的源集里**不要**引 `kotlinx-coroutines`：官方发行版没有 `ohosArm64` 变体。
3. 编鸿蒙前必须设 `OHOS_SDK_HOME`（其下要有 `native/`），并用 JDK 17 跑 Gradle。
4. `libshared.so` 与 `libshared_api.h` 是产物，已 gitignore；改完 Kotlin 代码
   必须重跑 `copyOhosArtifacts`，否则 DevEco 打进 hap 的是旧代码。
5. ArkTS 依赖 `@kuikly-open/render` 的版本必须与 Kuikly 严格一致（`2.11.0`）。
