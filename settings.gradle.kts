rootProject.name = "baby-growth"

enableFeaturePreview("TYPESAFE_PROJECT_ACCESSORS")

pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
        // Kuikly 2.5.0 之后的核心构件发布在腾讯 Maven 仓库
        maven { url = uri("https://mirrors.tencent.com/nexus/repository/maven-tencent/") }
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.PREFER_SETTINGS)
    repositories {
        google()
        mavenCentral()
        maven { url = uri("https://mirrors.tencent.com/nexus/repository/maven-tencent/") }

        // Kotlin/JS 从这里下载 Node 发行包（默认仓库会被 PREFER_SETTINGS 忽略）
        ivy {
            name = "NodeDistributions"
            url = uri("https://nodejs.org/dist")
            patternLayout {
                artifact("v[revision]/[artifact]-v[revision]-[classifier].[ext]")
            }
            metadataSources { artifact() }
            content { includeModule("org.nodejs", "node") }
        }
    }
}

/**
 * 工程分层（对齐 SortRss）：app / client / common / server 四层，单向依赖。
 *
 * 依赖方向：
 *   app:*  ──▶ client:*  ──▶ common:*  ◀── server:*（bootstrap → adaptor/application/infrastructure）
 *
 * app:*    各平台宿主壳工程。只有 androidApp / h5App / miniApp 是 Gradle 模块；
 *          iosApp / ohosApp / macApp 是 Xcode / DevEco 原生工程，不进 Gradle。
 * client:* Kuikly 客户端：契约、数据实现、UI。只依赖 common，不被 common 反向依赖。
 * common:* 跨端共享：领域模型、HTTP 契约、业务规则、基础设施。客户端与服务端共用；
 *          common:domain 不依赖任何模块与框架。
 * server:* Spring Boot 后端（Java 21），四层由外到内。
 *
 * 原生微信小程序是独立仓库（../miniprogram），不进本构建。
 */

// ===== common：跨端共享 =====
include(":common:domain")
include(":common:api")
include(":common:business")
include(":common:foundation")
include(":common:shared")

// ===== client：Kuikly 客户端 =====
include(":client:composer")
include(":client:contract:data")
include(":client:contract:all")
include(":client:impl-data:network")
include(":client:impl-data:mock")
include(":client:ui:app")
include(":client:ui:components")
include(":client:ui:navigation")
include(":client:ui:theme")
include(":client:ui:feature:timeline")

// ===== app：平台宿主壳 =====
include(":app:androidApp")
include(":app:h5App")
include(":app:miniApp")

// ===== server：Spring Boot 后端 =====
include(":server:application")
include(":server:adaptor")
include(":server:infrastructure")
include(":server:bootstrap")

// ===== home：首页静态站（发布到 GitHub Pages）=====
include(":home")
