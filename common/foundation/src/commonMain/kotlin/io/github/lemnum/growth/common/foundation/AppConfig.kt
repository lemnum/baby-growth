package io.github.lemnum.growth.common.foundation

/**
 * 全局常量。所有端共享，禁止放平台相关实现。
 */
object AppConfig {
    const val APP_NAME: String = "宝宝成长日记"

    /** 后端 API 基地址。真机联调时改成局域网 IP 或已备案域名。 */
    const val API_BASE_URL: String = "http://10.0.2.2:8080/api"

    /** Kuikly 页面名，必须与 @Page("...") 中声明的一致。 */
    const val PAGE_HOME: String = "home"
}
