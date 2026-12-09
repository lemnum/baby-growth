# AGENTS.md — 宝宝成长日记（跨端 + 后端）

本仓库 = Kuikly 跨端客户端 + Spring Boot 后端。本文件是硬约束，改代码前必须先读。

原生微信小程序在**另一个独立仓库** `../miniprogram`，不要在本仓库里出现小程序前端代码。

## 0. 铁律：不得提交任何可关联现实身份或线上的信息

**本仓库会推送到远端，按公开对待。** 下列内容一律不得出现在任何被提交的文件或元数据里 ——
代码、注释、文档、测试数据、示例配置、日志样例、截图、commit message、分支名、issue/PR 正文：

| 类别 | 不得出现的内容 |
|---|---|
| 网络标识 | 域名、子域名、泛域名、服务器公网/内网 IP、源站地址、host:port 组合、CDN/WAF 回源地址 |
| 支付方式 | 支付商户号、收款账号、银行卡号、支付渠道密钥、账单与交易截图 |
| 现实身份 | 真实姓名、邮箱、用户名/账号名、手机号、身份证号、住址、邮编、公司或组织名 |
| 平台账号 | Apple ID、微信 AppID/AppSecret/原始 ID、开放平台与公众号账号、其他第三方平台账号与 key |
| 各类凭证 | 密码、口令、私钥、token、Cookie、Session、AK/SK、含账号密码的数据库连接串、SSH 目标 |

判定标准一句话：**能顺着它定位到具体某个人、某台机器或某个线上账号的，就不提交。**

必须用到真实值时：
- 真值放进被 `.gitignore` 覆盖的本地文件，仓库只留 `.example` 模板与占位符
  （如 `docker/local.env.example`、`config/prod.example.js`）
- 文档与示例统一用显式占位：`<生产域名>`、`$SSH_HOST`、`REDACTED_HOST`，不留"看起来像真值"的写法
- 线上实况（主机规格、部署实测、巡检记录、账号来源）只写在 `ai_agents`（纯本地、无 remote）

违反的处理：**阻断级**。提交前 `bash scripts/git-hooks/pre-commit --all` 必须 0 命中，
不许用 `--no-verify` 或 `DAILY_SECRET_SCAN=off` 绕过；发现已提交的，不能只改当前文件 ——
旧提交仍在远端，须按 §7.6 改内容 + 重写历史，相关凭证立即轮换。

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
| SQLite（运行时） | `org.xerial:sqlite-jdbc` | 文件库 + WAL，已接入，见 §3 |
| Flyway | `flyway-core` + `spring-boot-flyway` | 迁移在 `server/infrastructure/src/main/resources/db/migration`。**Boot 4 必须显式引 `spring-boot-flyway` 模块，只引 `flyway-core` 不会触发迁移** |
| GraalVM | `25`（Oracle GraalVM 25.2.x） | **只用于 `nativeCompile`**；GraalVM 21 不支持插件默认的 metadata 仓库 schema。日常构建/测试用 JDK 21 |
| compileSdk / targetSdk | `34` | 本机只安装了 34+ 的 platform |
| minSdk | `24` | |

所有版本只在 `gradle/libs.versions.toml` 维护，模块里禁止写死版本号。

数据库口径以 `../ai_agents/docs/06-决策记录.md`（A2 / A5 / R9 / K1–K14）为准：运行时 SQLite、PG 只做测试；表结构与建表语句以 `../ai_agents/docs/08-数据库表设计.md` 为唯一事实源。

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

**持久化用 MyBatis-Plus（不是 JPA）；运行时是 SQLite**：

- 运行时 SQLite（WAL + `busy_timeout=5000` + 短事务，本期单实例）；PostgreSQL 只做测试/对照验证。
  类型约定：时间 `INTEGER`（UTC 毫秒）、布尔 `INTEGER 0/1`、枚举 `TEXT`；"哪一天"由应用层按 `Asia/Shanghai` 算区间。
- **PRAGMA 必须写进 JDBC URL**（`?journal_mode=WAL&busy_timeout=5000&...`），不要在代码里 `execute("PRAGMA ...")`：
  连接池会换连接，换到的那条不带设置。`server/bootstrap/src/main/resources/application.yml` 是唯一入口。
- **Hikari `maximum-pool-size: 1`**：单写者，池 > 1 只会把写冲突从"排队等 `busy_timeout`"变成 `SQLITE_BUSY`。
- 库文件目录由 `main()` 在 `SpringApplication.run` 前 `Files.createDirectories` 建好（SQLite 只建文件不建目录，
  缺目录直接 `SQLITE_CANTOPEN`）。路径优先级 `--db.path=` > `DB_PATH` 环境变量 > `./data/baby-growth.db`。
- 逻辑删除用 `deleted_seq`：`0` 有效，删除写自身 `id`，唯一索引一律带 `deleted_seq`。
  **不用 `@TableLogic`**（它只认 0/1 两个状态），写查询条件时手写 `deleted_seq = 0`。
- Mapper 接口放 `infrastructure/.../persistence/mapper`，手写 SQL 的 XML 放 `infrastructure/src/main/resources/mapper`，
  命名空间必须是 Mapper 的全限定名；单表 CRUD 用 `BaseMapper`，不要写。实体是 record，XML 用 `<constructor>` 映射，
  `javaType` 写 `_long` / `_int` / `_boolean`。
- **Mapper 必须在 `MybatisPlusConfig` 里显式声明成 `@Bean`（注入 `SqlSessionTemplate`）**，
  不要用 `@MapperScan`：AOT 把扫描结果固化成的 `MapperFactoryBean` 不带 `sqlSessionTemplate`，
  native 镜像一启动就报 `Property 'sqlSessionFactory' or 'sqlSessionTemplate' are required`。
- 主键按 SQLite `INTEGER PRIMARY KEY AUTOINCREMENT`（不用雪花 ID）。业务时间列是 `created_at` / `updated_at`
  （UTC 毫秒 `INTEGER`），**由用例层传入 `java.time.Clock` 取时间**，业务代码不许 `System.currentTimeMillis()`。
- 删除一律走 `deleted_seq` 逻辑删除；`UPDATE/DELETE` 不带 WHERE 会被 `BlockAttackInnerInterceptor` 拦下，
  真要做全表操作就显式写条件。
- **建表脚本只在 `server/infrastructure/src/main/resources/db/migration`**（Flyway `V1/V2/V3`），
  **由 `../ai_agents/scripts/gen-migrations.py` 从 `08-数据库表设计.md` 生成，禁止手改**；
  改表先改文档再重跑脚本（`--check` 用于 CI 比对漂移）。旧 `db/schema.sql` 已删除，不要恢复。
- 涉及 `@PathVariable` / `@RequestParam` 的模块必须开 `-parameters` 编译参数，否则 Boot 4 反射拿不到参数名。
- 若继续产出 GraalVM native 镜像，需先验证 `sqlite-jdbc` 本地库能打进镜像（资源 + `org.sqlite.lib.exportPath`）；
  本期以 JVM 方式运行（已实测），native 未验证。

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
- **接口契约的事实源是 `docs/api/`**（`README.md` 有错误码全集与通用约定，按域分 `auth` / `me` /
  `family` / `invite` / `diary` / `file` / `registration-invite` / `admin`）。
  改 Controller 的路径、字段、错误码 → **同一个提交里改契约**；新增业务码要同时进 `docs/api/README.md` §4。
  与 `ai_agents/docs/07-关键程序流.md` 冲突时**以代码为准**，偏差集中记在 `docs/api/README.md` §6，
  不要在两边各写一份"正确版本"。
- **`/api/admin/**` 的权限在用例层判**（`ROLE_ADMIN`，失败 `403/3007`），不进拦截器按路径前缀拦。
  新增管理端接口时，Service 方法第一行就要有 `requireAdmin`，不要指望"这个类都在 admin 包里"。

## 5. 非项目文件

所有非项目相关文件（临时脚本、抓包数据、截图、调试日志、设计草稿）一律放 `ai_agents/` 对应子目录：

`docs/` `scripts/` `data/` `logs/` `temp/`

`ai_agents/` 已被 `.gitignore` 排除，不会进入版本库。

## 6. 构建与运行

```bash
# 后端（默认库 ./data/baby-growth.db，首次启动自动 Flyway 建表）
./gradlew :server:bootstrap:bootRun
DB_PATH=./data/smoke.db ./gradlew :server:bootstrap:bootRun --args='--db.path=./data/smoke.db'
./gradlew :server:bootstrap:test

# 健康检查 / 验证码（验证服务是否真的起来了）
curl http://localhost:8080/api/health/db
curl http://localhost:8080/api/auth/captcha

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

## 7. 提交与签名（SSH 签名 + 推送）

本仓库的提交**必须用 SSH 签名**，作者与提交者统一为 `lemnum <lemnum@outlook.com>`
（已写进 `.git/config`，只对本仓库生效，不要去改全局）。

### 7.1 密钥与身份

- 认证/推送密钥：`~/.ssh/<auth-key>`（无口令）
- **签名密钥：`~/.ssh/<sign-key>`（有口令；口令明文在 `$SIGN_PASSPHRASE_FILE`）**
- GitHub 上两者必须分开登记：前者 Authentication Key，后者 Signing Key。
  同一把 key 不能既认证又签名，会加不上。
- 私钥口令**绝不读进上下文或日志**，只用下面的 askpass 方式让 `ssh-keygen` 自己去取。

### 7.2 一次性配置（本机已配好，换机器时照做）

```bash
git config user.name  lemnum
git config user.email lemnum@outlook.com
git config gpg.format ssh
git config user.signingkey "C:/Users/<user>/.ssh/<sign-key>.pub"
git config commit.gpgsign true
git config tag.gpgsign true

# 本地验签用，否则 --show-signature 只报 "No signature"
git config --global gpg.ssh.allowedSignersFile "C:/Users/<user>/.ssh/allowed_signers"
```

`allowed_signers` 一行即可：`lemnum@outlook.com ssh-ed25519 <签名公钥正文>`

### 7.3 提交（口令经 askpass 注入）

```bash
ASK=/tmp/.lm_ask.sh
printf '#!/bin/sh\ncat "$SIGN_PASSPHRASE_FILE"\n' > "$ASK" && chmod 700 "$ASK"
export DISPLAY=:0 SSH_ASKPASS="$ASK" SSH_ASKPASS_REQUIRE=force

git add -A && git commit -m "feat(xxx): ..."
```

`commit.gpgsign=true` 已默认开启，`git commit` 自动签，不必手写 `-S`。
密码文件是 CRLF，`ssh-keygen` 自己会吃掉尾部 `\r`，不用预处理。

### 7.4 校验

```bash
git log -1 --show-signature      # 期望 Good "git" signature for lemnum@outlook.com
git log --format='%G?' -3        # 期望每行 G
```

`%G?` 每条都要起一次 `ssh-keygen` 验签（1~2 秒/条），几十条全量校验会跑几分钟，抽样就够。

### 7.5 推送

```bash
git push origin main          # 常规
git push --force origin main  # 仅重写历史后
```

- remote 用 **`github-lemnum`** 别名（`~/.ssh/config` 里绑定了本账号认证密钥），
  形如 `git@github-lemnum:lemnum/baby-growth.git`。不要用 `git@github.com:`，
  本机有多套账号密钥，会撞到别人的 key。
- **本仓库是 SHA-256 对象格式**。在别处重新 `git init` 时必须
  `git init --object-format=sha256`，否则推上去报
  `mismatched algorithms: client sha1; server sha256`。`git clone` 出来的不用管。

### 7.6 不要把真密钥写进仓库

GitHub 开着 push protection：历史里只要有一处匹配规则的凭据，整条推送被拒（GH013），
连历史提交一起拦。测试需要固定样例时用编译期拼接或环境变量，例如
`"AKID" + "..."` 而不是完整字面量；真实凭据一律走环境变量。
