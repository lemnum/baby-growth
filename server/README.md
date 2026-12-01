# server — Spring Boot 后端（Java 21）

四个模块，由外到内单向依赖，业务规则不越过 `application`。

```
bootstrap ──▶ adaptor ──────▶ application
    │                              ▲
    └──────▶ infrastructure ───────┘
```

| 模块 | 职责 | 允许依赖 | 禁止 |
|---|---|---|---|
| `bootstrap` | 启动类、配置、集成测试。**只装配，不放业务** | adaptor / infrastructure / application | 写 Controller、写实体、写用例逻辑 |
| `adaptor` | HTTP 入站适配：Controller、请求/响应 DTO、参数校验 | application | 依赖 infrastructure；直接碰 JDBC/JPA |
| `application` | 用例编排与端口定义（interface），事务边界 | Spring 容器能力 | 依赖 Web、依赖数据库驱动、依赖 adaptor |
| `infrastructure` | 实现 application 声明的端口：持久化、外部服务、缓存 | application | 被 adaptor / application 反向依赖 |

## 为什么是 Java 而不是 Kotlin

客户端 Kuikly 把全工程的 Kotlin 锁在 `2.1.21`（腾讯只发布到这一档，没有 2.2+ 构件），
而 Spring Boot 4.2 的 BOM 期望 Kotlin `2.4.x`。后端若用 Kotlin，同一构建里就只能有一个 KGP，
必须给每个模块写 `resolutionStrategy.force` 把 `kotlin-stdlib` 压回 2.1.21，否则编译器会报
`Module was compiled with an incompatible version of Kotlin`。

用 Java 后：后端不依赖 Kotlin 工具链，Spring Boot BOM 想管到哪个 Kotlin 版本都无所谓，
而且编译更快（全量 test 28 秒，Kotlin 版本是 80 秒）。客户端与服务端仍然通过
`common:api` / `common:domain` 共享契约——这些是 Kotlin 模块，Java 能直接消费它们的 `jvm` 变体。

## 包结构

包名根 `com.babygrowth`，分层包名与模块名一致：

```
com.babygrowth                        bootstrap（启动类）
com.babygrowth.adaptor.controller      adaptor
com.babygrowth.application             application
com.babygrowth.infrastructure          infrastructure
```

源码目录是 `src/main/java`。分层说明同时写在 `package-info.java` 里，改动规则时两处一起改。

## 构建与运行

```bash
./gradlew :server:bootstrap:bootRun     # http://localhost:8080/api/health
./gradlew :server:bootstrap:test        # 全模块测试
./gradlew :server:bootstrap:bootJar     # 产出 server/bootstrap/build/libs/bootstrap.jar
```

## 当前进度

- P0 骨架：只有 `GET /api/health`，无数据库（`application.yml` 里的数据源是注释状态，保证本地没起 PostgreSQL 也能构建）。
- 规划中的九张表：`family / user / family_member / baby / post / comment / growth_record / vaccine_record / milestone`，
  落地时在 `infrastructure` 加 JPA 实体与仓储实现，端口接口写在 `application`。
