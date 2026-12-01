plugins {
    alias(libs.plugins.kotlin.multiplatform)
}

kotlin {
    js(IR) {
        browser {
            webpackTask {
                outputFileName = "h5App.js"
            }
        }
        binaries.executable()
    }

    sourceSets {
        val jsMain by getting {
            dependencies {
                implementation(project(":client:ui:app"))
                implementation(libs.kuikly.render.web.base)
                implementation(libs.kuikly.render.web.h5)
            }
        }
    }
}
