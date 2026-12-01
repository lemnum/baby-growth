# AGENTS.md — 宝宝成长日记（跨端 + 后端）

本仓库 = Kuikly 跨端客户端 + Spring Boot 后端。本文件是硬约束，改代码前必须先读。

原生微信小程序在**另一个独立仓库** `../miniprogram`，不要在本仓库里出现小程序前端代码。

## 1. 技术栈（版本不要随意升级）

| 项 | 版本 | 说明 |
|---|---|---|
| Kuikly | `2.11.0-2.1.21` | 版本号格式为 `<Kuikly 版本>-<Kotlin 版本>`，与 Kotlin 必须成对 |
| Kotlin | `2.1.21` | Kuikly 只发布到 2.1.21 档位，没有 2.2+ 构件 |
| AGP | `8.7.3` | 支持 compileSdk 34 |
| Gradle | `8.14.3` | Spring Boot 4.2 要求 >= 8.14；该版本同时兼容 AGP 8.7.3（已验证） |
| JDK | `21` | 前后端统一用 21 |
| Spring Boot | `4.2.0` | 后端框架，**Java 21** |
| MyBatis-Plus | `3.5.19` | 持久化框架，Boot 4 必须用 `mybatis-plus-spring-boot4-starter` |
| PostgreSQL | `17` | 唯一数据库；驱动版本由 Boot BOM 管，模块里不写 |
| GraalVM | `25`（Oracle GraalVM 25.2.x） | **只用于 `nativeCompile`**；GraalVM 21 不支持插件默认的 metadata 仓库 schema。日常构建/测试用 JDK 21 |
| compileSdk / targetSdk | `34` | 本机只安装了 34+ 的 platform |
| minSdk | `24` | |

所有版本只在 `gradle/libs.versions.toml` 维护，模块里禁止写死版本号。

升级 Kuikly 时必须同时确认三件事：新版本已在腾讯 Maven 仓库发布、对应 Kotlin 版本、各端渲染器版本一致。

**后端刻意用 Java，不用 Kotlin。** Kuikly 把全工程的 Kotlin 版本锁在 2.1.21（腾讯只发布到这一档），
而 Spring Boot 4.2 的 BOM 期望 2.4.x。后端若是 Kotlin，就得在每个模块里 `force` 压 stdlib 版本，
属于自找麻烦。用 Java 后后端完全不受 Kotlin 版本影响，编译也快得多。

版本目录里的 Kotlin 版本键叫 `kotlinVersion` 而不是 `kotlin`：`libs.versions.kotlin` 会和 KGP 注入的
`kotlin` 扩展同名，accessor 被遮蔽，在 build 脚本里调 `.get()` 会直接编译失败。

## 2. 目录约定（对齐 SortRss）

```
baby-growth/
├── app/                      平台宿主壳（androidApp / h5App / miniApp 是 Gradle 模块）
├── client/                   Kuikly 客户端：契约、数据实现、UI
│   ├── composer/             依赖组装（决定用哪个 impl-data 实现）
│   ├── contract/             客户端数据契约（data 具体契约 / all 聚合出口）
│   ├── impl-data/            契约实现：network（Ktor）/ mock（内存）
│   └── ui/                   app（根页面 + 全部 @Page）/ components / navigation / theme / feature
├── common/                   跨端共享，客户端与服务端共用
│   ├── domain/               领域模型，纯 Kotlin，不依赖任何模块与框架
│   ├── api/                  对外 HTTP 契约与 DTO
│   ├── business/             业务规则（依赖 domain、shared）
│   ├── foundation/           常量与基础工具（AppConfig 等）
│   └── shared/               通用能力
├── server/                   Spring Boot 后端（Java）
│   ├── bootstrap/            启动类 + 配置 + 集成测试（只装配，无业务）
│   ├── adaptor/              Controller（HTTP 入站适配）
│   ├── application/          用例与端口定义
│   └── infrastructure/       持久化 / 外部服务实现
├── home/                     首页静态站（发布到 GitHub Pages）
├── docs/                     设计文档与 API 契约
├── .github/workflows/        CI：首页发布
├── ai_agents/                非项目文件（已 gitignore）
└── gradle/libs.versions.toml 版本唯一来源
```

**总依赖方向**：

```
app:*  ──▶ client:*  ──▶ common:*  ◀── server:*
```

- `common:domain` 不依赖任何模块，也不引框架；
- `common:*` 不得依赖 `client:*` / `server:*` / `app:*`；
- `client:*` 只依赖 `common:*`；
- UI 层只依赖 `client:contract:*`，**不得直接依赖 `client:impl-data:*`**，实现由 `client:composer` 装配。

**后端依赖方向**：`bootstrap → adaptor / infrastructure`，`adaptor → application`，`infrastructure → application`。

- `application` 不依赖 Web，也不依赖数据库驱动；
- `adaptor` 不得依赖 `infrastructure`（要跨层就加 application 端口）；
- `application` / `adaptor` 不得反向依赖 `bootstrap`。

## 3. 代码归属规则

客户端：

- **Kuikly 的 `@Page` 只能写在 `client:ui:app`**。页面名全局唯一，按业务分子包：`pages/home`、`pages/post`、`pages/growth`。
- **`kuikly` Gradle 插件只允许 `client:ui:app` 应用**。插件会为每个应用它的模块生成 `KuiklyCoreEntry`，
  多个模块各自生成一份，Android 合并 dex 时会报 `Type ... is defined multiple times`。
  其他 UI 模块只引 `libs.kuikly.core` / `libs.kuikly.compose` 依赖，不引插件。
- `common:foundation` 只能放纯 Kotlin 代码（常量、日期计算、格式化），不得引用 Kuikly 或 Android API。
- 平台能力（图片加载、路由、线程、日志）通过 Kuikly 适配器在 `app:androidApp` 实现，不得写平台判断。
- 新增跨端依赖先加 `libs.versions.toml`，再用 `libs.xxx` 引用。

后端：

- **Java** 代码，包名根为 `com.babygrowth`；分层包名与模块名一致（`com.babygrowth.application` 等）。
- 源码目录是 `src/main/java`；新模块用 `java-library` + `java { toolchain { languageVersion = JavaLanguageVersion.of(21) } }`。
- Controller 只做参数校验与 DTO 转换，业务写在 application。
- 事务边界在 application，不在 Controller。
- 数据库相关代码只能出现在 `infrastructure`。

**持久化用 MyBatis-Plus（不是 JPA）**：

- Mapper 接口放 `infrastructure/.../persistence/mapper`，手写 SQL 的 XML 放 `infrastructure/src/main/resources/mapper`，
  命名空间必须是 Mapper 的全限定名；单表 CRUD 用 `BaseMapper`，不要写。
- **Mapper 必须在 `MybatisPlusConfig` 里显式声明成 `@Bean`（注入 `SqlSessionTemplate`）**，
  不要用 `@MapperScan`：AOT 把扫描结果固化成的 `MapperFactoryBean` 不带 `sqlSessionTemplate`，
  native 镜像一启动就报 `Property 'sqlSessionFactory' or 'sqlSessionTemplate' are required`。
- 主键 `IdType.ASSIGN_ID`（雪花 ID，Long 存库、给前端序列化成字符串）；`create_time` / `update_time`
  由 `AuditMetaObjectHandler` 自动填充，业务代码不许手写时间。
- 删除一律逻辑删除（`deleted` 字段）；`UPDATE/DELETE` 不带 WHERE 会被 `BlockAttackInnerInterceptor` 拦下，
  真要做全表操作就显式写条件。
- 建表脚本**只有一份**：`server/infrastructure/src/main/resources/db/schema.sql`，同时兼容 PostgreSQL 与
  H2 的 `MODE=PostgreSQL`（测试用它初始化），新增表直接往里加。

**GraalVM native 三条硬规则**：

1. 新增实体必须在 `PersistenceRuntimeHints` 里登记反射（`ACCESS_DECLARED_FIELDS` + 构造器 + 公开方法），
   Mapper 代理与 XML 资源由 `mybatis-plus-spring-boot-native-image` 自动处理，实体不会。
2. native 镜像把 `application.yml` 在**编译期固化**：改配置要重新 `nativeCompile`，线上只能靠环境变量 /
   命令行参数覆盖（`--spring.datasource.url=...`）。
3. 引入新的动态能力（自定义 TypeHandler、OGNL 复杂表达式、运行时加载 XML）必须补 hints；
   `nativeCompile` 开了 `--no-fallback`，缺提示会直接编译失败，而不是偷偷退回 JVM 模式。

## 4. 仓库边界

- 本仓库不包含小程序前端（WXML/WXSS）；小程序在 `../miniprogram`。
- 与小程序只通过 HTTP API 交互，不共享源码。
- API 基地址：后端 `server/bootstrap/src/main/resources/application.yml`；
  Kuikly 侧 `common/foundation/src/commonMain/kotlin/com/babygrowth/common/foundation/AppConfig.kt`。

## 5. 非项目文件

所有非项目相关文件（临时脚本、抓包数据、截图、调试日志、设计草稿）一律放 `ai_agents/` 对应子目录：

`docs/` `scripts/` `data/` `logs/` `temp/`

`ai_agents/` 已被 `.gitignore` 排除，不会进入版本库。

## 6. 构建与运行

```bash
# 后端
./gradlew :server:bootstrap:bootRun
./gradlew :server:bootstrap:test

# 本地 PostgreSQL（首次启动自动执行 schema.sql；重置数据加 down -v）
docker compose -f server/docker-compose.yml up -d

# 后端原生镜像（本机普通 JDK 21 不带 native-image，必须显式给 GraalVM 25 的 GRAALVM_HOME）
GRAALVM_HOME="C:/Program Files/Java/graalvm-25.2.4+7.1" \
  ./gradlew :server:bootstrap:nativeCompile
# 产物：server/bootstrap/build/native/nativeCompile/baby-growth-server.exe

# Android
./gradlew :app:androidApp:assembleDebug

# H5（Beta）
./gradlew :app:h5App:jsBrowserDevelopmentRun

# Kuikly 小程序（Beta）：产物在 app/miniApp/dist，用微信开发者工具打开该目录
./gradlew :app:miniApp:syncBundleToDist

# 首页静态站（产物在 home/build/dist）
./gradlew :home:syncHomeSite

# 鸿蒙：编 Kotlin 侧（libshared.so）并同步到 app/ohosApp
./gradlew -c settings.ohos.gradle.kts :client:ui:app:copyOhosArtifacts
```

iOS / macOS 在 Windows 上不能构建，只能在 Xcode 中打开 `app/iosApp`、`app/macApp`。

## 6.1 鸿蒙（HarmonyOS）的硬规则

鸿蒙这条链和主构建是**两套编译器**，不要混：

- 主构建用 Kotlin `2.1.21` + Kuikly `2.11.0-2.1.21`；
- 鸿蒙必须用华为定制工具链 `2.0.21-KBA-010` + Kuikly `2.11.0-2.0.21-ohos`，
  由 `settings.ohos.gradle.kts` 触发（该文件把 root 与模块的 buildFileName 指到
  `build.ohos.gradle.kts`）。
- 鸿蒙链只覆盖 `client:ui:app` 的依赖闭包（common + client），不构建 server / app 壳。

约束：

1. **不要**往主构建脚本（`build.gradle.kts`）里加 `ohosArm64()` ——
   官方 Kotlin 不支持该目标，会让整个工程 sync 失败。
2. 鸿蒙的源集里**不要**引 `kotlinx-coroutines`：官方发行版没有 `ohosArm64` 变体。
3. 编鸿蒙前必须设 `OHOS_SDK_HOME`（其下要有 `native/`），并用 JDK 17 跑 Gradle。
4. `libshared.so` 与 `libshared_api.h` 是产物，已 gitignore；改完 Kotlin 代码
   必须重跑 `copyOhosArtifacts`，否则 DevEco 打进 hap 的是旧代码。
   产物名固定为 `libshared.so`（`client:ui:app` 里显式设了 `baseName = "shared"`），
   因为宿主工程的 CMake 与 NAPI 已按这个名字链接。
5. ArkTS 依赖 `@kuikly-open/render` 的版本必须与 Kuikly 严格一致（`2.11.0`）。
6. 新增参与鸿蒙构建的模块时，除主 `build.gradle.kts` 外还要写 `build.ohos.gradle.kts`，
   并在 `settings.ohos.gradle.kts` 的 `ohosModules` 里登记。
