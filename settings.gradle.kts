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
 * 工程分层（对齐 SortRss：app / common / server 二级目录，单向依赖）
 *
 * app:*    各平台宿主壳工程。只有 androidApp / h5App / miniApp 是 Gradle 模块；
 *          iosApp / ohosApp / macApp 是 Xcode / DevEco 原生工程，不进 Gradle。
 * common:* 跨端共享代码。shared 是 Kuikly 页面与业务逻辑所在模块。
 * server:* Spring Boot 后端，四层由外到内 bootstrap / adaptor / infrastructure / application。
 *
 * 没有 client:* —— 原生微信小程序是独立仓库（../miniprogram），不进本构建。
 */
include(":common:foundation")
include(":common:shared")

include(":app:androidApp")
include(":app:h5App")
include(":app:miniApp")

include(":server:application")
include(":server:adaptor")
include(":server:infrastructure")
include(":server:bootstrap")
