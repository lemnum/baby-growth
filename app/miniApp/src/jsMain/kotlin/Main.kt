@file:JsExport
@file:OptIn(ExperimentalJsExport::class)

import com.tencent.kuikly.core.render.web.runtime.miniapp.core.App

/**
 * 微信小程序（Beta）入口。
 *
 * 目前只完成 App 生命周期初始化；renderView 需要配合 Kuikly 的
 * KuiklyRenderViewDelegator 与小程序页面容器，待页面功能开发时补齐。
 */
fun main() {
    App.onLaunch { }
    App.onShow { }
    App.onHide { }
}

@JsName("initApp")
fun initApp(options: dynamic = js("{}")) {
    App.initApp(options)
}
