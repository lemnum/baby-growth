# 架构与目录职责

> 面向修改本仓库的人。新增文件前先在这里确认「属于哪个目录、承担什么职责」。

## 1. 项目概览

宝宝成长日记：给一家人用的宝宝成长记录工具。Kotlin Multiplatform 单仓多模块，
Kuikly 客户端 + Spring Boot 服务端，共享 `common` 层。

| 项 | 值 |
|---|---|
| 语言 / 工具链 | 客户端 Kotlin 2.1.21，服务端 Java 21，JDK Toolchain 21 |
| 客户端 | Kuikly 2.11.0（六端：Android / iOS / HarmonyOS / H5 / 小程序 / macOS） |
| 服务端 | Spring Boot 4.2.0（Java） |
| 目标平台 | `android` / `js(browser)` / `ios*` / `macos*`，鸿蒙走 `ohosArm64` 独立构建链 |
| 构建 | Gradle Wrapper 8.14.3，AGP 8.7.3 |

## 2. 顶层目录

| 目录 | 职责 | 边界约束 |
| --- | --- | --- |
| `app/` | 各平台**入口壳**：启动、打包、平台适配 | 只放平台启动相关代码，业务逻辑不得写在这里 |
| `client/` | Kuikly 客户端：契约、数据实现、UI | 只依赖 `common/*`，不得被 `common/*` 反向依赖 |
| `common/` | 跨端共享层：领域、契约、业务规则、基础设施 | 客户端与服务端共用，禁止引入 `client/*`、`server/*` |
| `server/` | Spring Boot 服务端（分层架构，Java） | 只有 `server:bootstrap` 是可执行入口 |
| `home/` | 首页静态站（发布到 GitHub Pages） | 纯静态 HTML，无构建期依赖 |
| `docs/` | 设计与开发文档 | |
| `.github/` | CI/CD 工作流 | 改动工作流需说明影响 |
| `ai_agents/` | **非项目文件唯一允许存放地** | 已 gitignore，不参与构建与提交 |

## 3. 模块清单（`settings.gradle.kts` 实际 include 的）

```
:app:androidApp             Android 入口（assembleDebug 产出 APK）
:app:h5App                  H5 入口
:app:miniApp                Kuikly 小程序入口（产物同步到 dist/）

:client:composer            客户端组装 / 依赖注入
:client:contract:data       客户端数据契约（接口、模型）
:client:contract:all        契约聚合出口
:client:impl-data:network   契约实现：Ktor 网络
:client:impl-data:mock      契约实现：内存 mock
:client:ui:app              UI 应用装配 + 根页面 + **全部 @Page**
:client:ui:components       公共 UI 组件
:client:ui:navigation       页面导航
:client:ui:theme            主题、字体、资源
:client:ui:feature:timeline 业务功能：瀑布流

:common:domain              领域模型、值对象、领域规则与领域异常（纯 Kotlin，无框架依赖）
:common:api                 对外 HTTP 契约 / DTO
:common:business            跨端业务流程规则（依赖 domain、shared、foundation）
:common:foundation          常量与基础工具（纯 Kotlin 公历换算、AppConfig）
:common:shared              通用能力

:server:application         应用层 / 用例（Java）
:server:infrastructure      技术实现（持久化等）
:server:adaptor             适配层（HTTP 入口）
:server:bootstrap           启动与装配，唯一可执行入口

:home                       首页站点
```

## 4. 依赖方向（单向，禁止逆流）

```
app:*            ─┐
                  ├─→ client:*（contract / ui / composer）
client:*         ─┘        │
                           ↓
server:bootstrap ─→ server:{adaptor, application, infrastructure}
                           ↓
                    common:{business, api, foundation, shared}
                           ↓
                    common:domain
```

硬性规则：

- `common:domain` 不依赖任何其他模块，也不引入框架依赖
- `common:*` 不得依赖 `client:*` / `server:*` / `app:*`
- UI 层只依赖 `client:contract:*`，**不得直接依赖 `impl-data:*`**；实现由 `client:composer` 装配
- `@Page` 与 `kuikly` Gradle 插件只允许出现在 `client:ui:app`
- `server:*` 可以单向依赖 `common:*`；后端分层为 `application`（用例/端口）→ `common:domain` / `common:business` / `common:api`

### 4.1 简易 DDD 分层（common 与 server 的分工）

| 层 / 模块 | 放什么 | 不放什么 |
|---|---|---|
| `common:domain` | 聚合根（`Family`、`User`、`Diary`、`VaccinationGroup`）与聚合行为、值对象/规则对象（`CivilDay`、`FamilyName`、`FamilyPermissionRules`、`InviteRules`、`ChildProfileRules`、`Username`、`Nickname`、`PhoneNumber`、`AuthPolicies`、`VaccinePlanCalculator`、`GrowthRecord`、`GrowthRules`、`RemarkRules`、`PasswordPolicy`）、`DomainEvent`、领域仓储接口 `*Repository`、领域异常 `DomainException(code, message, kind)` | Spring / HTTP / 持久化 / 平台 API（含 `java.time`）；不感知 HTTP 状态码 |
| `common:business` | 跨端复用的业务流程规则（`DiaryPeriods` 本地月/日边界与「历史上的今天」、`GrowthAgeRules` 月龄换算、`ReminderWindow` / `DigestWindow` 通知投递窗口） | 用例编排、鉴权、事务、端口调用 |
| `common:foundation` | 纯 Kotlin 基础工具与常量（`CivilDate` 公历/epoch day/时区偏移换算、`AppConfig`） | Kuikly / Android / JVM API |
| `common:shared` | 通用能力 | 依赖 `server:*` / `client:*` |
| `common:api` | 对外 HTTP 契约 / DTO | 服务端实现 |
| `server:application` | 用例编排：鉴权、事务边界、注入 `Clock` → 加载聚合 → 调聚合行为 → 仓储 `save` → 提交后消费领域事件 → 读模型投影；读路径走 `application/port` 的 Store 查询与出站端口接口 | SQL / Mapper / Web、在 Service 里散写状态变更、重复实现 common 已有规则 |
| `server:infrastructure` | 实现 `application/port`：`persistence/store/*StoreImpl`（查询与单表写）、`persistence/repository/*RepositoryImpl`（聚合写指令→带 CAS 的写语句，0 行→冲突码）、MyBatis-Plus Mapper / 外部服务 | 业务规则（不变量/文案在聚合）；不得被 `application` / `adaptor` 反向依赖 |
| `server:adaptor` | Controller、DTO 转换、参数校验、统一响应与异常映射（`BizException` 与 `DomainException` 按 `kind` 映射 HTTP） | 业务规则、依赖 `infrastructure` |
| `server:bootstrap` | 启动、配置、Bean 装配、集成测试 | 业务逻辑 |

约定：

- **写路径走聚合 + 仓储，读路径保留 CQRS**：写用例加载聚合、调聚合行为，聚合只记录写指令（`drainMutations()`）
  与领域事件（`drainEvents()`）；`persistence/repository/*RepositoryImpl.save()` 把写指令按序翻译成带 CAS 的单表写，
  任一语句影响 0 行即抛 `DomainException` 回滚整批；事件在事务提交后由用例同步消费。查询不加载聚合，
  直接走 `application/port` 的 Store / 读模型 `Views`。
- **错误翻译在边界**：领域层抛 `DomainException`（`code` 沿用 `docs/api/README.md` §4，`kind` 表示
  `VALIDATION` / `UNAUTHENTICATED` / `FORBIDDEN` / `NOT_FOUND` / `CONFLICT` / `INTERNAL`），`ApiExceptionHandler`
  统一映射 HTTP 状态与 `{code,message}`（`INTERNAL`→500，仅系统装配错误用 `DomainException.internal`）；
  用例层自身的错误用 `BizException`（需要 `data` 或业务展示时用它）。
- **Java 调 Kotlin**：`common` 里的 `object` 入口用 `@JvmStatic` 暴露静态方法；`common` 的中文文案与业务码
  属于对外契约，迁移/重构不得改码改文案。
- **日期口径同源**：`common:foundation` 的 `CivilDate` 与 `common:domain` 的 `CivilDay` 是纯 Kotlin 公历/日换算，
  `DiaryPeriods`、`GrowthAgeRules`、`ReminderWindow`、`DigestWindow` 与各聚合都基于它；`common:domain` 只用
  Kotlin 标准库（不得引 `java.time`），时区固定东八区 `+480`。服务端 `java.time` 只保留在尚未迁移的本地日统计
  （如 `AdminUserService`、`AuditQuota`），且与 `app.album.tz-offset-minutes` 保持同一偏移。

## 5. 两个容易踩的构建约束

**Kuikly 插件只能在一个模块应用。** 插件会为每个应用它的模块生成 `KuiklyCoreEntry`，
多个模块各自生成一份，Android 合并 dex 时会报 `Type ... is defined multiple times`。
`client:ui:*` 里除 `ui:app` 外，都只引 `libs.kuikly.core` / `libs.kuikly.compose` 依赖，不应用插件。

**`@Page` 集中在一处。** 页面靠 KSP 扫描生成入口，处理器要按每个编译目标挂载。
集中在 `ui:app` 只需配 7 个 `ksp*` 依赖；散开会让每个 feature 模块重复配置，
且页面名（全局唯一）跨模块冲突时更难排查。

## 5.1 后端持久化与原生镜像

后端不是 JPA，是 **MyBatis-Plus + SQLite（运行时）**，PostgreSQL 仅用于测试/对照验证，
并且要能编成 GraalVM 原生可执行文件。这带来几条跨模块的约束：

- **分层不变**：SQL 只出现在 `infrastructure`（Mapper + XML），`application` 只声明端口，
  `adaptor` 只调端口。`GET /api/health/db` 就是这么串起来的：`DatabaseHealthPort`（application）
  ← `ConfigDatabaseHealthProbe`（infrastructure）← `DatabaseHealthController`（adaptor）。
- **AOT 需要显式提示**：MyBatis-Plus 3.5.17+ 的 `mybatis-plus-spring-boot-native-image` 负责
  TypeHandler 与 `mapper-locations` 下的 XML；**实体类的反射登记由 `PersistenceRuntimeHints` 负责**，
  新增实体必须在那里加一行；**Mapper 由 `MybatisPlusConfig` 里的 `@Bean` 显式声明**（`@MapperScan`
  在 AOT 下生成的 `MapperFactoryBean` 缺 `sqlSessionTemplate`，native 一启动就报错）。
  `nativeCompile` 带 `--no-fallback`，漏登记的后果是编译失败而不是运行时才炸。
- **AOT 产物要手动挂进镜像**：Boot 4.2 + native-build-tools 1.1.20 这套组合里，`nativeCompile`
  的依赖链不会自动带上 `processAot`，`bootstrap/build.gradle.kts` 里显式把 `aot` source set 的
  runtimeClasspath 挂到 native 二进制上，否则镜像能编出来但一启动就 `ClassNotFoundException`。

**数据口径按 SQLite 定**：时间存 UTC 毫秒 `INTEGER`、布尔 `INTEGER 0/1`、枚举 `TEXT`；
逻辑删除 `deleted_seq=0` 有效、删除写自身 `id`，唯一索引都带 `deleted_seq`；
WAL + `busy_timeout=5000` + 短事务，本期单实例。三条实现约束都是**配置项而非代码**：
PRAGMA 写进 JDBC URL（连接池换连接不会丢）、Hikari 池大小 1（单写者）、
库文件目录由 `main()` 在 `run` 前预建（SQLite 只建文件不建目录）。当前全量结构见
[`../db/schema.md`](../db/schema.md)，建表约定见 [`../db/conventions.md`](../db/conventions.md)。

**建表脚本只放 `server/infrastructure/src/main/resources/db/migration`**（`scripts/git-hooks/layout.tsv` 强制）：
**V11 起手写、只追加**，V1–V10 是历史上由文档切片生成的。已执行文件改一个字节就是改 checksum，
Flyway 启动直接失败。结构快照 `../db/schema.md` 由 `scripts/db/dump_schema.py` 实跑生成，可随时刷新，
**不要再引入第二份手写 DDL**。Boot 4 必须显式引 `spring-boot-flyway` 模块，
只引 `flyway-core` 不会触发迁移（表现为 `no such table`）。

native 镜像若继续产出，需先验证 `sqlite-jdbc` 本地库能打进镜像（资源 + `org.sqlite.lib.exportPath`）；
本期以 JVM 方式运行（已实测），native 未验证。

## 6. 新增模块的三步

1. `settings.gradle.kts` 中 `include(":a:b")`；
2. 需要新依赖/插件版本时，补**根** `gradle/libs.versions.toml`；
3. 在本文 §3 登记职责与依赖关系；若影响分层规则，同步 `AGENTS.md` §2 / §3。

模块若参与客户端 UI 或鸿蒙构建，还要额外写 `build.ohos.gradle.kts` 并在
`settings.ohos.gradle.kts` 的 `ohosModules` 里登记。
