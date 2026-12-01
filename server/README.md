# server — Spring Boot 后端（Kotlin）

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

## 包结构

包名根 `com.babygrowth`，分层包名与模块名一致：

```
com.babygrowth                        bootstrap（启动类）
com.babygrowth.adaptor.controller      adaptor
com.babygrowth.application             application
com.babygrowth.infrastructure          infrastructure
```

源码目录是 `src/main/kotlin`（不是 `src/main/java`）。

## 分层约定为什么写在这里

Java 用 `package-info.java` 承载模块级说明，Kotlin 没有这个载体。不要为了写文档造空类或空文件，
说明集中在本文档。改动分层规则时同步改本文件与根目录 `AGENTS.md`。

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
