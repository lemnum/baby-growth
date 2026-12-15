# 宝宝成长日记 · 跨端与后端

一个仓库装两件事：**Kuikly 跨端客户端**（`app/` + `client/` + `common/`）和 **Spring Boot 后端**（`server/`）。
目录分层对齐 SortRss：`app / client / common / server` 四层单向依赖，版本集中在 `gradle/libs.versions.toml`。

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
├── client/                      Kuikly 客户端
│   ├── composer/                依赖组装（选哪个 impl-data 实现）
│   ├── contract/data|all/       客户端数据契约与聚合出口
│   ├── impl-data/network|mock/  契约实现：Ktor 网络 / 内存 mock
│   └── ui/                      app（根页面 + 全部 @Page）/ components / navigation / theme / feature
├── common/                      跨端共享，客户端与服务端共用
│   ├── domain/                  领域模型（纯 Kotlin，不依赖任何模块）
│   ├── api/                     对外 HTTP 契约与 DTO
│   ├── business/                业务规则
│   ├── foundation/              常量与基础工具（AppConfig）
│   └── shared/                  通用能力
├── server/                      Spring Boot 后端（Java 21，四层）
│   ├── bootstrap/               启动类、application.yml、集成测试
│   ├── adaptor/                 Controller（HTTP 入站适配）
│   ├── application/             用例与端口定义
│   └── infrastructure/          持久化与外部服务实现
├── home/                        首页静态站（发布到 GitHub Pages）
├── docs/                        设计文档、API 契约
├── .github/workflows/           CI：首页发布
├── ai_agents/                   非项目文件（已 gitignore）
├── gradle/libs.versions.toml    版本唯一来源
└── settings.gradle.kts
```

依赖方向：`app:* → client:* → common:* ← server:*`。细节见 `AGENTS.md` 与 `docs/dev/architecture.md`。

## 环境要求

- **JDK 21**（后端 Java 21；Kuikly / AGP 8.7 在 JDK 21 下已验证可构建）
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

# 首页静态站：产物在 home/build/dist
./gradlew :home:syncHomeSite

# 鸿蒙：编 Kotlin 侧（libshared.so）并同步到 app/ohosApp
# 需先设置 OHOS_SDK_HOME，详见 app/ohosApp/README.md
./gradlew -c settings.ohos.gradle.kts :client:ui:app:copyOhosArtifacts

# 全量构建
./gradlew build
```

## 平台支持状态

| 平台 | 模块 | 成熟度 | 在 Windows 上可构建 |
|---|---|---|---|
| Android | `app/androidApp` | 正式稳定 | ✅ 已实机运行 |
| iOS | `app/iosApp` | 正式稳定 | ❌ 需 macOS + Xcode |
| HarmonyOS | `app/ohosApp` | 正式稳定 | ✅ Kotlin 侧与 hap 打包已验证 |
| Web (H5) | `app/h5App` | Beta | ✅ |
| 微信小程序（Kuikly） | `app/miniApp` | Beta | ✅ |
| macOS | `app/macApp` | Alpha | ❌ 需 macOS + Xcode |
| 后端 | `server/*` | — | ✅ |
| 首页 | `home/` | — | ✅ |

## 关键版本

| 项 | 版本 |
|---|---|
| Kuikly | `2.11.0-2.1.21` |
| Kotlin（仅客户端） | `2.1.21` |
| AGP | `8.7.3` |
| Gradle | `8.14.3` |
| Spring Boot | `4.2.0` |
| JDK | `21` |

全部集中在 `gradle/libs.versions.toml`，模块里不写死版本号。

**后端用 Java，不用 Kotlin。** Kuikly 把全工程 Kotlin 锁在 2.1.21（腾讯只发布到这一档，没有 2.2+ 构件），
而 Spring Boot 4.2 的 BOM 期望 2.4.x。后端若用 Kotlin 就得每个模块 `force` 压 stdlib，纯属自找麻烦；
用 Java 后后端完全不受 Kotlin 版本影响，编译也快得多（28 秒 vs 80 秒）。

**鸿蒙例外**：官方 Kotlin 不支持 `ohosArm64`，鸿蒙这条链单独使用华为定制工具链
`2.0.21-KBA-010` + Kuikly `-ohos` 构件（`2.11.0-2.0.21-ohos`），通过
`settings.ohos.gradle.kts` 触发，与主构建互不干扰。两者版本都记在
`libs.versions.toml` 的“鸿蒙”分组里。

> Kuikly 2.5.0 之后的构件不在 Maven Central，`settings.gradle.kts` 已加入腾讯 Maven 仓库。

## 新增一个 Kuikly 页面

1. 在 `client/ui/app/src/commonMain/kotlin/io/github/lemnum/growth/client/ui/app/pages/` 下新建类，继承 `Pager`；
2. 加 `@Page("页面名")` 注解，页面名全局唯一；
3. 壳工程用同名 `pageName` 打开：`KuiklyRenderActivity.start(context, "页面名", JSONObject())`。

`@Page` 与 `kuikly` 插件都只能出现在 `client:ui:app`，原因见 `AGENTS.md` §3。

## 新增一个后端接口

从外到内加三处，不要跨层：

1. `server/application` — 定义用例接口与出参 DTO；
2. `server/infrastructure` — 实现 application 声明的端口（数据库、外部服务）；
3. `server/adaptor` — 写 Controller，调用 application 的用例。

`server/bootstrap` 只负责装配，不放业务代码。

## 首页发布

`home/` 是纯静态站（一个 HTML，内联 CSS，无构建依赖）。推送到 `main` / `master` 后，
`.github/workflows/deploy-page.yml` 会跑 `:home:syncHomeSite` 并推到 `gh-pages` 分支。

首次启用需要在仓库 Settings → Pages 里把 Source 选为 `gh-pages` 分支根目录。
