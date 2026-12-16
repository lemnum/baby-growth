package io.github.lemnum.growth.adaptor.web;

import io.github.lemnum.growth.application.file.FileService;
import java.nio.file.Path;
import java.nio.file.Paths;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * 认证拦截的挂载点 + 图片的静态映射。
 *
 * <p>登录与健康检查是公开接口，其余 {@code /api/**} 一律要 token。
 * 但 {@code /files/**} <b>刻意不鉴权</b>，原因有两条：
 * <ol>
 *   <li>{@code <image>} 标签发不出 {@code Authorization} 头，小程序/浏览器都没法给图片带 token</li>
 *   <li>文件名是 128 位随机 UUID，路径本身就是凭证（capability URL），猜不出来</li>
 * </ol>
 * 代价是：<b>链接一旦泄漏（转发、截图、日志），图片就公开了</b>。真要做强隔离得走签名 URL
 * 或网关校验，那是接入 OSS 时一起做的事；现在加一层半吊子鉴权只会让人误以为安全。
 */
@Configuration(proxyBeanMethods = false)
public class WebConfig implements WebMvcConfigurer {

    private final AuthInterceptor authInterceptor;
    private final Path fileRoot;

    public WebConfig(AuthInterceptor authInterceptor,
                     @Value("${app.file.root:./data/files}") String fileRoot) {
        this.authInterceptor = authInterceptor;
        this.fileRoot = Paths.get(fileRoot).toAbsolutePath().normalize();
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(authInterceptor)
                .addPathPatterns("/api/**")
                // register/invite 必须公开：这时用户还没有账号，不可能带 token
                // entry-config 同理：未登录访客要先知道示例模式开没开
                .excludePathPatterns("/api/auth/login/**", "/api/auth/register/**",
                        "/api/auth/sms/**", "/api/auth/captcha", "/api/auth/entry-config",
                        "/api/health/**");
    }

    @Override
    public void addResourceHandlers(ResourceHandlerRegistry registry) {
        // 尾斜杠不能省：没有它等于"把 /files 当成一个文件"，只有 /files/xxx 能命中
        String location = fileRoot.toUri().toString();
        if (!location.endsWith("/")) {
            location = location + "/";
        }
        registry.addResourceHandler(FileService.URL_PREFIX + "**")
                .addResourceLocations(location)
                // 路径含随机 UUID，内容永不变更，可以长缓存；不加这行每次滚动都会重新拉一遍图
                .setCachePeriod(31536000);
    }
}
