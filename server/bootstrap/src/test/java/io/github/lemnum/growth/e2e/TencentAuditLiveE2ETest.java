package io.github.lemnum.growth.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import io.github.lemnum.growth.application.port.AuditPort;
import io.github.lemnum.growth.infrastructure.integration.tencent.TencentCloudApi;
import com.jayway.jsonpath.JsonPath;
import java.time.Duration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;

/**
 * 真密钥冒烟：验证「凭据 + 签名 + 网络」这条链路在真实腾讯云上成立。
 *
 * <p><b>默认不跑</b>。要跑得同时给环境变量：
 * <pre>
 * TENCENT_AUDIT_LIVE=1 \
 * TENCENT_AUDIT_SECRET_ID=AKID... \
 * TENCENT_AUDIT_SECRET_KEY=... \
 * ./gradlew :server:bootstrap:test --tests "*TencentAuditLiveE2ETest*" --no-daemon
 * </pre>
 *
 * <p><b>为什么必须 --no-daemon</b>：Gradle 测试进程的环境变量继承自构建进程，
 * 而复用的 daemon 是上一次启动时抓的 env。不加这个参数，会看到"密钥明明 export 了却报缺密钥"。
 *
 * <p><b>这个类验证什么、不验证什么</b>：它证明的是**凭据与签名在真实服务上可用**、
 * 以及审核不可用时用户流程不被拖垮。它<b>不</b>证明审核判得准——没有开通内容安全套餐的账号
 * 拿到的是 {@code UnauthorizedOperation.Unauthorized}，那时 {@link #textAuditVerdict()} 只会
 * 打印"待审"，属于本用例预期的通过路径。要验证判得准，得在开通后人工发几条样本看结论，
 * 见 {@code docs/dev/audit.md} §5。
 */
@SpringBootTest(properties = {
        "app.audit.provider=tencent",
        // 从环境变量取，不落盘、不进 git。缺失时下面三个用例会被 JUnit 直接跳过（类级条件）
        "app.audit.tencent.secret-id=${TENCENT_AUDIT_SECRET_ID:}",
        "app.audit.tencent.secret-key=${TENCENT_AUDIT_SECRET_KEY:}",
        "app.audit.tencent.region=${TENCENT_AUDIT_REGION:ap-guangzhou}",
        // 真实往返比 mock 慢一个数量级；3s 在弱网下会误判成"超时 → 待审"，掩盖真问题
        "app.audit.tencent.timeout-ms=10000",
        "app.audit.tencent.image-timeout-ms=15000"
})
@EnabledIfEnvironmentVariable(named = "TENCENT_AUDIT_LIVE", matches = "1")
class TencentAuditLiveE2ETest extends E2eSupport {

    @Autowired
    private AuditPort audit;

    @Value("${app.audit.tencent.secret-id}")
    private String auditSecretId;

    @Value("${app.audit.tencent.secret-key}")
    private String auditSecretKey;

    /** 用 sts:GetCallerIdentity 自证：它是免费接口，不需要开通任何套餐，能干净地隔离"签名对不对"。 */
    @Test
    @DisplayName("真密钥能通过签名校验（sts:GetCallerIdentity）")
    void credentialsAndSignatureAreAccepted() {
        TencentCloudApi api = new TencentCloudApi(auditSecretId, auditSecretKey, "ap-guangzhou");
        String raw = api.call("sts.tencentcloudapi.com", "sts", "GetCallerIdentity",
                "2018-08-13", "{}", Duration.ofSeconds(10));

        assertThat(raw).as("签名被拒时这里会是 AuthFailure.SignatureFailure").doesNotContain("\"Error\"");
        assertThat(raw).contains("\"AccountId\"");
        System.out.println("[冒烟] 身份校验通过：" + raw);
    }

    @Test
    @DisplayName("文本审核：调用得通，且失败绝不变成驳回")
    void textAuditVerdict() {
        AuditPort.Result result = audit.judge(null, "今天带宝宝去公园", "他第一次自己走路，笑得很开心。");

        System.out.println("[冒烟] 文本审核裁决 = " + result.verdict() + " / " + result.reason());
        // 关键不变量：第三方不可用只能落到 PENDING（放行但仅作者可见），
        // 不能 REJECT——用户没做错任何事，不该被驳回
        assertThat(result.verdict()).isNotEqualTo(AuditPort.Verdict.REJECT);
    }

    @Test
    @DisplayName("审核不可用时发布仍返回 200，日记落库")
    void publishingSurvivesAuditOutage() throws Exception {
        String token = login("support-audit-live", "13220000001");
        long familyId = createFamily(token, "审核冒烟家");
        long childId = addChild(familyId, token, "小满");

        String body = callAuth(post("/api/families/" + familyId + "/diaries"), token,
                "{\"childId\":" + childId + ",\"title\":\"冒烟一条\",\"content\":\"看看审核挡不挡得住发布\"}");
        String auditStatus = JsonPath.read(body, "$.data.auditStatus");
        long diaryId = JsonPath.<Number>read(body, "$.data.diaryId").longValue();

        System.out.println("[冒烟] 发布成功 diaryId=" + diaryId + " auditStatus=" + auditStatus);
        // 套餐正常时是 published，未开通/超时是 auditing(仅作者可见)——两者都对，
        // 不对的是 500 或被驳回
        assertThat(auditStatus).isIn("published", "auditing");
        assertThat(jdbc.queryForObject("SELECT audit_status FROM diary WHERE id = ?", String.class, diaryId))
                .as("落库状态要与接口返回一致").isEqualTo(auditStatus);
    }
}
