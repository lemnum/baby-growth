package io.github.lemnum.growth.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import io.github.lemnum.growth.application.audit.PolicyAuditPort;
import io.github.lemnum.growth.application.port.AuditPort;
import io.github.lemnum.growth.infrastructure.integration.tencent.TencentAuditClient;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * {@code AUDIT_PROVIDER=tencent} 时的装配与降级。
 *
 * <p>这个类的价值全在**属性名**上：`app.audit.tencent.secret-id` 写成 `secretId`、
 * 或条件装配的 havingValue 拼错，单元测试都发现不了（单元测试是直接 new 的），
 * 而线上表现是"审核从来没生效"。起一个真容器是最便宜的发现方式。
 *
 * <p>密钥是假的。所以这条链路必然失败（要么密钥被拒，要么本机没网），
 * 而这恰好是我们想验证的：**失败不能变成驳回，也不能变成 500**，只能落到"待审"。
 * 断言因此在有网/无网两种机器上都成立。
 *
 * <p>图片那条不走这里：上传接口的 `PENDING` 是"按通过处理"，断言它需要造一次真上传，
 * 而"图片审核失败不挡上传"已经由 {@link TencentAuditClientTest} 在端口层覆盖。
 */
@SpringBootTest(properties = {
        "app.audit.provider=tencent",
        "app.audit.tencent.secret-id=AKIDwiringTestOnly0000000000000000",
        "app.audit.tencent.secret-key=wiring-test-only-not-a-real-key",
        "app.audit.tencent.timeout-ms=1500",
        "app.audit.tencent.image-timeout-ms=1500"
})
class TencentAuditWiringE2ETest extends E2eSupport {

    @Autowired
    private AuditPort audit;

    @Test
    @DisplayName("provider=tencent 时装配的是真实现（外层包策略开关），不是 mock")
    void tencentClientIsWired() {
        // AuditPortConfig 统一返回 PolicyAuditPort(real, config)：先确认装饰器在场，再看里面选的是谁
        assertThat(audit).isInstanceOf(PolicyAuditPort.class);
        assertThat(ReflectionTestUtils.getField(audit, "delegate")).isInstanceOf(TencentAuditClient.class);
    }

    @Test
    @DisplayName("密钥无效/网络不通时不驳回也不 500，落回「待审」")
    void failedAuditFallsBackToPending() throws Exception {
        String token = login("support-tencent-audit", "13321000001");
        long familyId = createFamily(token, "审核接入验证家");
        long childId = addChild(familyId, token, "小满");

        String body = callAuth(post("/api/families/" + familyId + "/diaries"), token,
                "{\"childId\":" + childId + ",\"title\":\"今天天气不错\",\"content\":\"下楼走了两圈\"}");

        // 200 而不是 400：审核没出结果不是用户的错
        assertThat(JsonPath.<String>read(body, "$.data.auditStatus")).isEqualTo("auditing");
        Long diaryId = JsonPath.<Number>read(body, "$.data.diaryId").longValue();

        String status = jdbc.queryForObject("SELECT audit_status FROM diary WHERE id = ?",
                String.class, diaryId);
        assertThat(status).as("回填不能把待审改成 pass").isEqualTo("auditing");
    }
}
