plugins {
    alias(libs.plugins.kotlin.multiplatform)
}

kotlin {
    js(IR) {
        browser {
            webpackTask {
                outputFileName = "miniApp.js"
            }
            commonWebpackConfig {
                devtool = null
            }
        }
        binaries.executable()
    }

    sourceSets {
        val jsMain by getting {
            dependencies {
                implementation(project(":common:shared"))
                implementation(libs.kuikly.render.web.base)
                implementation(libs.kuikly.render.web.miniapp)
            }
        }
    }
}

/**
 * 把 webpack 产物同步到小程序壳工程，供 dist/pages/index/index.js require。
 */
tasks.register<Copy>("syncBundleToDist") {
    dependsOn("jsBrowserDevelopmentWebpack")
    from(layout.buildDirectory.dir("kotlin-webpack/js/developmentExecutable")) {
        include("miniApp.js")
    }
    into(layout.projectDirectory.dir("dist/lib"))
}
