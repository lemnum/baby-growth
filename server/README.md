# server — Spring Boot 后端（Java 21 · MyBatis-Plus · GraalVM Native）

四个模块，由外到内单向依赖；领域规则与跨端业务流程规则在 `common:*`（Kotlin），
`application` 只做用例编排，本仓库 Java 侧不重复实现 `common` 里已有的规则。

```
bootstrap ──▶ adaptor ──────▶ application ──▶ common:*
    │                              ▲              ├─ common:domain（领域模型/值对象/领域策略/DomainException）
    └──────▶ infrastructure ───────┘              ├─ common:business（跨端业务流程规则）
                                                  ├─ common:api（HTTP 契约）
                                                  └─ common:foundation（纯 Kotlin 基础换算）
```

| 模块 | 职责 | 允许依赖 | 禁止 |
|---|---|---|---|
| `bootstrap` | 启动类、配置、集成测试。**只装配，不放业务** | adaptor / infrastructure / application | 写 Controller、写实体、写用例逻辑 |
| `adaptor` | HTTP 入站适配：Controller、请求/响应 DTO、参数校验、统一异常映射 | application、common:domain | 依赖 infrastructure；直接碰 JDBC |
| `application` | 用例编排与端口定义（interface），事务边界；编排 `common` 规则 | common:domain / common:business / common:api、Spring 容器能力 | 依赖 Web、依赖数据库驱动、依赖 adaptor；重复实现 common 规则 |
| `infrastructure` | 实现 application 声明的端口：持久化、外部服务、缓存 | application | 被 adaptor / application 反向依赖；写业务规则 |
| `common:domain` | 领域模型、值对象、领域策略与不变量、`DomainException` | 无（纯 Kotlin） | Spring / HTTP / 平台 API |
| `common:business` | 跨端业务流程规则（如 `DiaryPeriods`、`GrowthAgeRules`） | domain / shared / foundation | Spring / 数据库 / HTTP |
| `common:foundation` | 纯 Kotlin 基础工具与常量（如 `CivilDate`） | 无 | 平台 API |
| `common:api` | 对外 HTTP 契约 / DTO | domain | server / client |

## 技术栈

| 项 | 选择 | 说明 |
|---|---|---|
| Web | Spring Boot `4.2.0` | Java 21，`spring-boot-starter-web` |
| 持久化 | MyBatis-Plus `3.5.19` | 必须用 `mybatis-plus-spring-boot4-starter`；Boot 3 的 starter 在 Boot 4 下自动配置不上 |
| 数据库 | SQLite（运行时，WAL 模式） | `org.xerial:sqlite-jdbc`，文件库；表结构见 [`../docs/db/`](../docs/db/README.md) |
| 迁移 | Flyway `V1/V2/V3` | `spring-boot-flyway` + `flyway-core`；**Boot 4 必须显式引前者，只引 `flyway-core` 不会触发迁移** |
| 测试库 | SQLite 文件库（每测试随机名） | 不用内存库：`mode=memory&cache=shared` 在最后一条连接关闭时销毁，Flyway 迁完关连接表就没了 |
| 原生镜像 | GraalVM `25`（Oracle GraalVM 25.2.x）+ `org.graalvm.buildtools.native` `1.1.20` | 只用于 `nativeCompile`；日常构建/测试仍是 JDK 21 |

MyBatis-Plus 从 3.5.17 才引入 `mybatis-plus-spring-boot-native-image`（AOT 阶段自动注册 Mapper 代理、
实体、TypeHandler 和 `mapper-locations` 下的 XML 资源），所以版本不能降到 3.5.16 以下；
`mybatis-plus-jsqlparser` 也必须同一档，否则分页拦截器和 SQL 解析器对不上。

## 为什么是 Java 而不是 Kotlin

客户端 Kuikly 把全工程的 Kotlin 锁在 `2.1.21`（腾讯只发布到这一档，没有 2.2+ 构件），
而 Spring Boot 4.2 的 BOM 期望 Kotlin `2.4.x`。后端若用 Kotlin，同一构建里就只能有一个 KGP，
必须给每个模块写 `resolutionStrategy.force` 把 `kotlin-stdlib` 压回 2.1.21，否则编译器会报
`Module was compiled with an incompatible version of Kotlin`。

用 Java 后：后端不依赖 Kotlin 工具链，Spring Boot BOM 想管到哪个 Kotlin 版本都无所谓，
而且编译更快。客户端与服务端仍然通过 `common:api` / `common:domain` 共享契约——
这些是 Kotlin 模块，Java 能直接消费它们的 `jvm` 变体。

## 包结构

包名根 `io.github.lemnum.growth`，分层包名与模块名一致：

```
io.github.lemnum.growth                                      bootstrap（启动类）
io.github.lemnum.growth.config                               bootstrap（Clock 等 Bean）
io.github.lemnum.growth.adaptor.controller                    adaptor
io.github.lemnum.growth.adaptor.web                           adaptor（统一响应、异常处理、鉴权拦截器）
io.github.lemnum.growth.application
io.github.lemnum.growth.application.port                      出站端口（由 infrastructure 实现）
io.github.lemnum.growth.application.{auth,family,diary,growth,vaccination,notification}  用例
io.github.lemnum.growth.application.model                     读模型（record Views）
io.github.lemnum.growth.application.error                     BizException + 错误码
io.github.lemnum.growth.infrastructure.persistence
io.github.lemnum.growth.infrastructure.persistence.config     MyBatis-Plus 装配 / native hints
io.github.lemnum.growth.infrastructure.persistence.entity     持久化对象（@TableName）
io.github.lemnum.growth.infrastructure.persistence.mapper     Mapper 接口
io.github.lemnum.growth.infrastructure.persistence.store      端口实现（查询与单表写）
io.github.lemnum.growth.infrastructure.persistence.repository 聚合仓储（写指令→带 CAS 的写语句）
io.github.lemnum.growth.infrastructure.security               HMAC token、图形验证码
io.github.lemnum.growth.infrastructure.integration            微信 / 短信（假实现 + 端口）
io.github.lemnum.growth.infrastructure.bootstrap              启动时初始化（首个管理员）
```

`common:*` 的包根同为 `io.github.lemnum.growth.common`：聚合根、值对象/领域策略、`DomainEvent`、领域仓储接口与
`DomainException` 在 `common.domain.{auth,family,diary,growth,vaccination,shared}`；业务流程规则在
`common.business.{diary,growth,notification}`（如 `DiaryPeriods`、`ReminderWindow` / `DigestWindow`）；
基础换算在 `common.foundation.CivilDate`。

源码目录是 `src/main/java`；SQL 类资源在 `infrastructure/src/main/resources/{db/migration,mapper}`。

## 简易 DDD：写路径与读路径

- **写**：`application` 用例在事务内鉴权 → 用聚合仓储加载聚合（`Family`、`User`、`Diary`、`VaccinationGroup`、`GrowthRecord`）
  → 调聚合行为（聚合只记录写指令与领域事件）→ `repository.save(aggregate)` → 事务提交后消费 `drainEvents()`。
  `infrastructure` 的 `persistence/repository/*RepositoryImpl` 把 `drainMutations()` 按序翻译成既有 Store 的带 CAS 写语句，
  任一语句影响 0 行即抛 `DomainException`（沿用既有冲突码与文案），整批回滚。`common:domain` 不碰 SQL、不依赖存储。
- **读**：查询继续走 `application/port` 的 Store 读模型与 `application/model` 的 `Views`，不为读加载聚合。
- 领域层是纯 Kotlin（`common:domain` 仅标准库）：日期用 `CivilDay`，时间用 epoch 毫秒，时区固定东八区 `+480`；
  领域异常 `DomainException(code, message, kind)` 由 `adaptor` 的 `ApiExceptionHandler` 按 `kind` 映射 HTTP
  （`VALIDATION` / `UNAUTHENTICATED` / `FORBIDDEN` / `NOT_FOUND` / `CONFLICT` / `INTERNAL`）。

## 持久化约定

- **Mapper + XML**：接口在 `persistence/mapper`，手写 SQL 的 XML 在 `resources/mapper`，命名空间是接口全限定名。
  单表增删改查用 `BaseMapper`，不要重复写。实体是 Java `record`，XML 用 `<constructor>` 映射，
  `javaType` 写 `_long` / `_int` / `_boolean`。
- **Mapper 用 `@Bean` 注册，不用 `@MapperScan`**：AOT 固化出来的 `MapperFactoryBean` 只写
  `mapperInterface` / `addToConfig`，不带 `sqlSessionTemplate`，native 启动直接失败
  （`Property 'sqlSessionFactory' or 'sqlSessionTemplate' are required`）。所以在 `MybatisPlusConfig`
  里显式写 `MapperFactoryBean<XxxMapper> xxxMapper(SqlSessionTemplate)`——**新增 Mapper 加一个 @Bean**。
- **PRAGMA 写进 JDBC URL**（`?journal_mode=WAL&busy_timeout=5000&synchronous=NORMAL&foreign_keys=false`）。
  代码里 `execute("PRAGMA ...")` 只在"恰好拿到那条连接"时生效，换连接就丢。
- **Hikari 池大小 1**：单写者，池 > 1 只会把写冲突从"排队等 `busy_timeout`"变成 `SQLITE_BUSY`。
- **库文件目录预建**：`BabyGrowthApplication.main()` 在 `run` 前 `Files.createDirectories`。
  路径优先级 `--db.path=` > `DB_PATH` > `./data/baby-growth.db`。
- **主键**：`INTEGER PRIMARY KEY AUTOINCREMENT`，不用雪花 ID。
- **时间**：列类型 `INTEGER`（UTC 毫秒），**由用例层注入 `java.time.Clock` 取时间后写进实体**，
  不用 `AuditMetaObjectHandler`，业务代码不出现 `System.currentTimeMillis()`。
- **逻辑删除**：`deleted_seq`（`0` 有效、删除写自身 `id`、唯一索引都带它）。**不用 `@TableLogic`**，
  查询条件手写 `deleted_seq = 0`。
- **拦截器**：`PaginationInnerInterceptor`（单页上限 100，防刷）、`BlockAttackInnerInterceptor`
  （UPDATE/DELETE 无 WHERE 直接抛异常）。分页对外一律游标 `(post_time, id)`，`OFFSET` 禁用。
- **建表脚本只在 `db/migration`**：Flyway `V*`（现到 `V20`），**V11 起手写、只追加**；
  已执行文件改一个字节就是改 checksum，Flyway 启动直接失败。
  当前结构快照见 [`../docs/db/schema.md`](../docs/db/schema.md)，由 `scripts/db/dump_schema.py` 实跑生成。
- **`-parameters` 必须开**：`@PathVariable` / `@RequestParam` 靠反射取参数名，`java-library` 模块默认不保留，
  三个模块的 `build.gradle.kts` 都加了 `options.compilerArgs.add("-parameters")`。

## 构建与运行

```bash
# 1. 起服务（默认库 ./data/baby-growth.db，首次启动 Flyway 建表；不需要 Docker）
./gradlew :server:bootstrap:bootRun
DB_PATH=./data/smoke.db ./gradlew :server:bootstrap:bootRun

# 2. 确认真的起来了
curl http://localhost:8080/api/health/db      # {"database":"UP"}
curl http://localhost:8080/api/auth/captcha   # 返回图形验证码 token

# 3. 测试（集成测试自带独立文件库，跑完即弃）
./gradlew :server:bootstrap:test

# 4. 可执行 jar
./gradlew :server:bootstrap:bootJar

# 5. 原生镜像（需要 GraalVM 25，见下节；sqlite-jdbc 的 native 打包未验证）
GRAALVM_HOME="C:/Program Files/Java/graalvm-25.2.4+7.1" \
  ./gradlew :server:bootstrap:nativeCompile
./server/bootstrap/build/native/nativeCompile/baby-growth-server.exe
```

数据源默认 `jdbc:sqlite:./data/baby-growth.db?journal_mode=WAL&busy_timeout=5000&synchronous=NORMAL&foreign_keys=false`，
用 `DB_PATH` 或 `--db.path=` 改路径。`foreign_keys=false`：SQLite 外键默认关闭且无法在连接级保证，
一致性由应用层事务负责。测试跑完 `server/bootstrap/build/test-db-*.db` 可随时删。

## GraalVM Native 注意点

- **必须显式指定 GraalVM，而且要用 25**：本机同时装了普通 Oracle JDK 21 和多个 GraalVM，Gradle 把它们
  都识别成 `vendor=Oracle`，靠 vendor 匹配区分不开，所以插件按 `java.toolchain` → `GRAALVM_HOME` →
  `JAVA_HOME` 的顺序找 `native-image`，本地跑要传 `GRAALVM_HOME`。
  GraalVM 21（23.1.x）**不行**：插件默认拉取的 reachability-metadata 仓库（1.0.23）用了新版 schema，
  21 的 native-image 不认，会直接报 `does not provide a reachability-metadata schema`；
  日常的编译和测试仍然用 JDK 21，只有这一步用 GraalVM 25。
- **AOT 是独立插件**：Spring Boot 4 把 AOT 拆成 `org.springframework.boot.aot`（`processAot`），
  它与 `spring-boot` 插件同构件、无独立版本号，所以 `server/bootstrap/build.gradle.kts` 里用
  `apply(plugin = "org.springframework.boot.aot")` 挂上。少了它镜像能编出来，但一启动就
  `ClassNotFoundException: ...WebMvcWebApplicationTypeDeducer`。
- **配置在编译期固化**：`application.yml` 会被打进二进制，改端口 / 数据源要重新编译，运行时只能用
  环境变量或 `--spring.datasource.url=...` 这类参数覆盖。
- **反射要显式登记**：MyBatis-Plus 的 native 模块负责 Mapper / TypeHandler / XML，实体由
  `PersistenceRuntimeHints` 负责——**新增实体记得在那里加一行**。
- **失败不降级**：`--no-fallback`，缺 hints 直接编译失败，不会悄悄做成「必须有 JVM 才能跑」的镜像。
- 构建产物平台相关：Windows 上产出 `.exe`，要给 Linux 容器用就在 Linux 里编（或 `bootBuildImage`）。

## 当前进度（V1 骨架 · 最小闭环已跑通）

- `GET /api/health`（进程存活）、`GET /api/health/db`（走 Mapper 的数据库探活）。
- **Flyway 三份迁移**：`V1` 25 表 / 58 索引、`V2` RBAC 5 条种子、`V3` 配置 1 条种子，由文档生成。
- **16 个实体 + 19 个 Mapper**：`sys_user`、`sys_user_identity`、`sys_user_role`、`login_session`、`sms_code`、
  `sms_send_log`、`idempotency_key`、`family`、`family_member`、`family_permission_switch`、`child`、
  `diary`、`diary_like`、`diary_comment`、`file_asset`，外加两个纯 XML Mapper（`family_deletion`、`system_config`）。
- **端到端可用**：`e2e/` 下 18 个测试类共 119 个用例（其中 3 个是真密钥冒烟，默认跳过）
  + `infrastructure` 下 3 个单元测试类 38 个用例，合计 157 个。
  覆盖静默登录 → 短信绑定 → 建家庭 → 加宝宝 → 发日记 → 详情 → 编辑 → 删除 → 游标翻时间轴、
  审核驳回/超时分支、图片上传与孤儿清理、回收站恢复与到期清盘、成员/邀请/开关、
  转让创建者与三段式删除家庭、点赞幂等与计数不漂移、评论的引用快照与权限对称、
  相册的本地月分组与三元组游标、宝宝档案的编辑/删除/称谓、
  审核接腾讯云/微信的装配与降级。
- **接口**：`/api/auth/{login/silent,captcha,sms/send,sms/verify,me}`、
  `/api/families`（GET 我的家庭列表、POST 建）、`/api/families/{familyId}/children`（POST 加宝宝）、
  `.../children/{childId}`（GET 详情、PUT 编辑、DELETE 删除）、
  `.../children/{childId}/relations/{memberId}`（PUT 设置称谓）、
  `/api/families/{familyId}/diaries`（POST 发、GET 时间轴）、
  `/api/families/{familyId}/diaries/{diaryId}`（GET 详情、PUT 编辑、DELETE 删除）、
  `.../diaries/deleted` 与 `.../diaries/{id}/restore`（回收站）、
  `.../diaries/{id}/like`（POST/DELETE）、`.../diaries/{id}/likes`、
  `.../diaries/{id}/comments`（GET/POST）、`.../diaries/{id}/comments/{commentId}`（DELETE）、
  `.../diaries/album`（图片流）与 `.../diaries/album/months`（月份索引）、
  `.../files/images`（上传）、`.../members`（列表/移除/退出）、`.../invites` 与 `/api/invites/*`、
  `.../switches`、`.../transfer`、`.../deletion` 与 `.../delete-{request,cancel,confirm}`。
- **详情 / 编辑 / 删除**：详情一次 join 出宝宝名与作者名，返回服务端算好的 `canEdit` / `canDelete` /
  `canLike` / `canComment` / `likedByMe`；编辑只允许改标题与正文（创建者也不行），改完重新送审、
  `edit_count+1`；删除是逻辑删除（`deleted_seq = id`）并进回收站，图片与自己用同一个 `purge_at` 快照。
- **点赞与评论**：点赞靠 `INSERT OR IGNORE` 撞唯一键判首次（并发连点只加一次），
  取消写 `deleted_seq = id`（否则"点—取—点—取"第二轮撞键）；计数与业务行同事务，`MAX(..., 0)` 兜底。
  评论是扁平 + 引用，**引用存快照**（被引评论删了也显示原话）；文本评论同步送审、驳回**不落库**，
  表情评论只校验编码格式且不送审。契约见 `docs/api/diary.md` §10–§12。
- **相册按月分组**：两个只读接口——`/album/months` 给每月准确张数与封面（聚合 SQL + 窗口函数），
  `/album` 给按月折叠的扁平图流（三元组游标 `(post_time, diary_id, sort_no)`）。
  分月按**本地时区**算（`app.album.tz-offset-minutes`，默认 480）：`post_time` 是 UTC 毫秒，
  直接按 UTC 分月会让"11 月 1 日 07:30 发的图"落进 10 月。可见性与时间轴逐字相同，
  只出 `file_asset.status='normal'` 的图。契约见 `docs/api/diary.md` §13。
- **宝宝档案**：详情一包带 `canEdit` / `canDelete` / `canSetRelation` / `activeDiaryCount`
  与"家人怎么称呼他"的称谓列表；编辑整包替换（owner 恒可、家长/小孩看 `child.edit` 开关）；
  删除只认 owner 且**名下有活跃日记就拒绝**（`403/3015`，message 带条数），
  回收站里的日记不阻断（那些是用户已主动删过的内容，拿它们挡会让档案永远删不掉）；
  删除时级联清 `child_account_binding` 与 `family_member_child_relation`——只删档案会让
  `isChildBound` 永远为 true，那个 id 从此绑不上也解不开。
- **家人称谓**：`family_member_child_relation` 是"成员 × 宝宝"的一条记录，不是成员字段
  （一家两个孩子时"妈妈"各一条）。写入是 upsert（先 UPDATE 再 INSERT，不用 `REPLACE INTO`
  换掉自增 id）；`null` / 空串统一归一成 `NULL`。创建者改任何人、家长只改自己、小孩不改。
  契约见 `docs/api/family.md` §3.1–§3.4。
- **审核三态是真的**：事务内写 `auditing`、事务外调 `AuditPort`、回来 CAS 回填。
  驳回 `400/1014`（记录保留、仅作者可见、可改重提），超时保持 `auditing` 且返回 200。
  审核方仍是假实现 `MockAuditClient`，裁决由 `app.audit.mock-verdict` 控制（pass/reject/auditing）。
- **`GET /api/families`**：一次返回「我所在的家庭（含角色、状态、实时成员数）+ 每家的宝宝 + 配额」，
  两次查询收工（家庭一条、宝宝一条 `IN (...)`），按 `familyId` 分组，不在循环里查。
  `frozen` 可见（`writable=false`）、`purging` 不返回；新用户返回空数组而不是 404。
- **发日记幂等**：`requestId` + `idempotency_key.ux_idem`，重复提交返回首次 `diaryId`，在途冲突 `409/5002`。
  实现上不能用 `DuplicateKeyException` 判 SQLite 唯一键（错误码 19 会落成 `UncategorizedSQLException`），
  撞键判定下沉到 `IdempotencyStoreImpl`，端口只返回 boolean。
- **鉴权**：HMAC 无状态 token（`userId.expireAt.sig`，常量时间比对）+ 拦截器三层（认证 → 家庭成员 → 权限点）。
- **假实现占位**：微信 `MockWechatClient`（`mock:openid|unionid`）、短信 `LoggingSmsSender`（打日志）、
  图形验证码 `InMemoryCaptchaService`（进程内，多实例要换 Redis）。上线前替换这三个。
- **内容审核已有真实现**：`AUDIT_PROVIDER=tencent` 时装配 `TencentAuditClient`
  （TMS 文本 + IMS 图片，TC3-HMAC-SHA256 自己签，不引官方 SDK）。三态映射、fail-open 取舍、
  配置项与**上线冒烟清单**见 `docs/dev/audit.md`。默认仍是 `MockAuditClient`，
  自动化测试全部离线。真密钥冒烟是 `TencentAuditLiveE2ETest`（`TENCENT_AUDIT_LIVE=1` 才跑）。
- **也要能免费过审**：`AUDIT_PROVIDER=wechat` 接微信 `msgSecCheck`（免费），
  只需小程序 AppID/AppSecret。**文本可用、图片未接入**——微信图片审核只有异步接口，
  要求公网可下载的 `media_url` 与消息推送回调，与"先审后存"冲突；补齐路径见
  `docs/dev/audit.md` §8.4。默认的 `mock` 等于关闭审核（启动打 WARN）。
- **默认等于关闭审核**：`AUDIT_PROVIDER=mock` + `mock-verdict=pass` 就是"不检测、直接过"，
  启动时会打一条 WARN。开发内测够用；上架前要么切 `tencent`（付费），
  要么接微信免费的 `msgSecCheck` / `mediaCheckAsync`（见 `docs/dev/audit.md` §7）。
- 真实进程实测：`bootRun` + `DB_PATH=./data/smoke.db` 起服务 → `/api/health/db` 返回 `{"database":"UP"}`、
  `/api/auth/captcha` 返回 token、静默登录返回 `needPhone=true` + ticket，`smoke.db`/`-shm`/`-wal` 三文件并存（WAL 生效）。
- 表结构见 [`../docs/db/schema.md`](../docs/db/schema.md)；改表规则见 [`../docs/db/README.md`](../docs/db/README.md)。
- 未做：成长曲线、按年月跳转的相册导航（接口已支持 `month`，前端没做年份入口）、日记导出；
  改家庭名/封面、邀请回执与推送；**没有"家庭成员之间换绑宝宝"**、没有解绑小孩账号的入口；
  回收站没有"立即清空"入口。
- native：`sqlite-jdbc` 的本地库打包（资源 + `org.sqlite.lib.exportPath`）未验证，本期只交付 JVM 运行方式。

落地路径（新增一张表 / 一个接口时照这个顺序）：
新增 `db/migration/V{n+1}__*.sql` → 跑 `scripts/db/dump_schema.py` 刷新 `docs/db/schema.md` → 实体进 `persistence/entity` →
Mapper 接口进 `persistence/mapper` + 在 `MybatisPlusConfig` 加 `@Bean` + XML 进 `resources/mapper` →
实体与 Mapper 在 `PersistenceRuntimeHints` 各登记一行 → 端口写 `application/port`、实现在 `infrastructure` →
用例写 `application/{auth,family,diary}` → Controller 写 `adaptor/controller`。
