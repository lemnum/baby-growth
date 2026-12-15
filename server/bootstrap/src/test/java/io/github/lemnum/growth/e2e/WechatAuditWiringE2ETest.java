package io.github.lemnum.growth.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.github.lemnum.growth.application.audit.PolicyAuditPort;
import io.github.lemnum.growth.application.port.AuditPort;
import io.github.lemnum.growth.infrastructure.integration.wechat.WechatAuditClient;
import com.jayway.jsonpath.JsonPath;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * {@code AUDIT_PROVIDER=wechat} 时的装配与降级。
 *
 * <p>价值同样在**属性名与身份链路**上：{@code app.wechat.secret} 拼错、审核拿不到 openid、
 * 条件装配写错，单元测试都发现不了（单元测试直接 new，openid 也是手传的）。
 *
 * <p>密钥是假的，所以真实调用必然被微信拒（40013 invalid appid），或本机没网。
 * 而这正是要验证的：<b>失败不能变成驳回，也不能变成 500</b>，只能落"待审"。
 * 断言因此在有网/无网两种机器上都成立。
 *
 * <p>另一件只有起真容器才能验证的事：<b>openid 能从 {@code sys_user_identity} 里取到</b>。
 * 登录时写的是 {@code appid + "_" + openid}，审核时按 {@code app.wechat.appid} 切前缀；
 * 两边只要有一处用了不同的 appid，就会静默退化成"缺 openid → 待审"——功能没坏，
 * 审核却永远不生效。这里的日记断言能抓到这种退化：真被拒时是 {@code auditing}，
 * 而"缺 openid"也是 {@code auditing}，光看状态分不出来，所以下面额外断言了 openid 本身。
 */
@SpringBootTest(properties = {
        "app.audit.provider=wechat",
        "app.wechat.appid=wx-wiring-test-appid",
        "app.wechat.secret=wiring-test-only-secret",
        "app.audit.wechat.timeout-ms=1500"
})
class WechatAuditWiringE2ETest extends E2eSupport {

    @Autowired
    private AuditPort audit;

    @Test
    @DisplayName("provider=wechat 时装配的是微信实现（外层包策略开关），不是 mock")
    void wechatClientIsWired() {
        // AuditPortConfig 统一返回 PolicyAuditPort(real, config)：先确认装饰器在场，再看里面选的是谁
        assertThat(audit).isInstanceOf(PolicyAuditPort.class);
        assertThat(ReflectionTestUtils.getField(audit, "delegate")).isInstanceOf(WechatAuditClient.class);
    }

    @Test
    @DisplayName("登录写入的 miniapp 身份能被解析成 openid")
    void openidIsResolvedFromIdentity() throws Exception {
        String token = login("support-wechat-openid", "13210000009");
        long userId = userIdOf(token);

        // 登录用的是 mock:xxx，identifier = appid + "_" + "xxx"
        String identifier = jdbc.queryForObject(
                "SELECT identifier FROM sys_user_identity WHERE user_id = ? AND provider = 'miniapp'",
                String.class, userId);
        assertThat(identifier).isEqualTo("wx-wiring-test-appid_support-wechat-openid");
    }

    @Test
    @DisplayName("审核不可用时发布仍 200，日记落库")
    void publishingSurvivesAuditFailure() throws Exception {
        String token = login("support-wechat-audit", "13210000001");
        long familyId = createFamily(token, "微信审核验证家");
        long childId = addChild(familyId, token, "小满");

        String body = callAuth(post("/api/families/" + familyId + "/diaries"), token,
                "{\"childId\":" + childId + ",\"title\":\"今天天气不错\",\"content\":\"下楼走了两圈\"}");

        // 假 appid 必然被拒 → 待审。200 而不是 400：审核没出结果不是用户的错
        assertThat(JsonPath.<String>read(body, "$.data.auditStatus")).isEqualTo("auditing");
        Long diaryId = JsonPath.<Number>read(body, "$.data.diaryId").longValue();
        assertThat(jdbc.queryForObject("SELECT audit_status FROM diary WHERE id = ?",
                String.class, diaryId)).isEqualTo("auditing");
    }

    @Test
    @DisplayName("图片审核未接入 → 上传照常成功（待审按通过处理）")
    void uploadSucceedsWhileImageAuditMissing() throws Exception {
        String token = login("support-wechat-image", "13210000002");
        long familyId = createFamily(token, "微信图片审核家");

        MockMultipartFile part = new MockMultipartFile("file", "a.png", "image/png", png());
        String body = mvc.perform(multipart("/api/families/" + familyId + "/files/images").file(part)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);

        // 上传接口没有"待审"返回态，PENDING 必须按通过处理——否则用户选了图却传不上去。
        // 这条断言确保"图片没审"不会顺带把上传也弄坏
        assertThat(JsonPath.<Number>read(body, "$.data.fileId").longValue()).isPositive();
    }

    private static byte[] png() throws Exception {
        BufferedImage image = new BufferedImage(4, 3, BufferedImage.TYPE_INT_RGB);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(image, "png", out);
        return out.toByteArray();
    }
}
