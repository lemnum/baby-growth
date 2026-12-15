package io.github.lemnum.growth.e2e;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 静态图片路径的缺失语义。
 *
 * <p>来历同样是首次部署：{@code GET /files/nonexistent.jpg} 返回 <b>500 + ERROR 堆栈</b>，
 * 因为 Spring 6.1 的 {@code NoResourceFoundException} 落到了兜底异常处理。
 * 用户侧看到"服务开小差了"，而真实情况只是文件不在了。
 *
 * <p>单元测试发现不了这条——它需要"静态资源处理器 + 全局异常处理"同时在场的完整链路。
 */
class StaticResourceE2ETest extends E2eSupport {

    @Test
    @DisplayName("/files/ 下不存在的文件是 404，不是 500")
    void missingFileIsNotFound() throws Exception {
        mvc.perform(get("/files/nonexistent.jpg"))
                .andExpect(status().isNotFound());
    }
}
