import kotlinx.browser.document

/**
 * H5 宿主入口。
 *
 * H5 端（Beta）目前只做最小启动：挂载一个容器，后续接入 KuiklyRenderViewDelegator 后
 * 即可承载 shared 模块中的 @Page 页面。
 */
fun main() {
    document.body?.innerHTML = """
        <div id="kuikly-root" style="width:100vw;height:100vh;display:flex;align-items:center;justify-content:center;font-family:sans-serif;">
            <div style="text-align:center">
                <h2>宝宝成长日记</h2>
                <p style="color:#999">H5 宿主已启动（Kuikly Web Renderer 待接入）</p>
            </div>
        </div>
    """.trimIndent()
}
