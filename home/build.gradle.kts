plugins {
    base
}

/**
 * 首页静态站。
 *
 * 只做两件事：把 src/ 下的静态资源同步到 build/dist，再打成一个 zip。
 * 不引 node/npm —— 首页是纯静态 HTML + 内联 CSS，没有构建期依赖，
 * 少一层工具链就少一个 CI 上会挂的地方。
 *
 * 发布：`.github/workflows/deploy-page.yml` 把 build/dist 推到 gh-pages 分支。
 */
val syncHomeSite by tasks.registering(Sync::class) {
    group = "distribution"
    description = "把首页静态资源同步到 build/dist（GitHub Pages 发布目录）"
    from(layout.projectDirectory.dir("src"))
    into(layout.buildDirectory.dir("dist"))
}

tasks.register<Zip>("packageHomeSite") {
    group = "distribution"
    description = "把 build/dist 打成 home-site.zip，便于本地预览或离线分发"
    dependsOn(syncHomeSite)
    from(layout.buildDirectory.dir("dist"))
    archiveFileName.set("home-site.zip")
    destinationDirectory.set(layout.buildDirectory.dir("distributions"))
}
