package io.github.lemnum.growth.client.ui.app.pages

import io.github.lemnum.growth.common.foundation.AppConfig
import com.tencent.kuikly.core.annotations.Page
import com.tencent.kuikly.core.base.Color
import com.tencent.kuikly.core.base.ViewBuilder
import com.tencent.kuikly.core.pager.Pager
import com.tencent.kuikly.core.views.Text
import com.tencent.kuikly.core.views.View

/**
 * 首页占位页。
 *
 * 后续瀑布流、宝宝切换、家庭管理等页面都放在本模块的 pages 目录下。
 * 页面名由 @Page("...") 决定，壳工程通过同名 pageName 打开。
 */
@Page("home")
internal class HomePage : Pager() {

    override fun body(): ViewBuilder {
        return {
            attr {
                backgroundColor(Color.WHITE)
            }

            View {
                attr {
                    flex(1f)
                    allCenter()
                }

                Text {
                    attr {
                        text(AppConfig.APP_NAME)
                        fontSize(24f)
                        color(Color(0xFF333333))
                        marginBottom(12f)
                    }
                }

                Text {
                    attr {
                        text("Kuikly 工程骨架已就绪")
                        fontSize(14f)
                        color(Color(0xFF999999))
                    }
                }
            }
        }
    }
}
