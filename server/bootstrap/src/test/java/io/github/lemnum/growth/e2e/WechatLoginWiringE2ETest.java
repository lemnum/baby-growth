package io.github.lemnum.growth.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.lemnum.growth.application.port.WechatPort;
import io.github.lemnum.growth.infrastructure.integration.wechat.WechatLoginClient;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/**
 * {@code WECHAT_MOCK=false} 时的装配。
 *
 * <p>这条测试的来历是真实事故：本地与全部自动化用例都跑 {@code mock=true}，
 * 于是"生产实现根本不存在"这件事在 142 个用例全绿的情况下一直没被发现，
 * 直到第一次部署到服务器，上下文报
 * {@code required a bean of type 'io.github.lemnum.growth.application.port.WechatPort'} 起不来。
 *
 * <p>单元测试挡不住这类问题——它直接 {@code new} 实现类，绕过了条件装配。
 * 只有起真容器、把开关拨到生产位，才能验证"两个实现恰好有一个在场"。
 */
@SpringBootTest(properties = {
        "app.wechat.mock=false",
        "app.wechat.appid=wx-wiring-test-appid",
        "app.wechat.secret=wiring-test-only-secret"
})
class WechatLoginWiringE2ETest extends E2eSupport {

    @Autowired
    private WechatPort wechat;

    @Test
    @DisplayName("WECHAT_MOCK=false 时装配的是真实实现，不是假实现")
    void productionImplementationIsWired() {
        assertThat(wechat).isInstanceOf(WechatLoginClient.class);
    }
}
