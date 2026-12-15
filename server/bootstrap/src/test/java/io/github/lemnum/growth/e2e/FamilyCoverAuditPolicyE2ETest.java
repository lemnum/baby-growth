package io.github.lemnum.growth.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import com.jayway.jsonpath.JsonPath;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MvcResult;

/**
 * 审核策略热开关（{@code audit_text_mode / audit_image_mode}）的整链路验证。
 *
 * <p>容器仍以 {@code mock-verdict=reject} 启动——这是最坏情况：审核在、且判驳回。
 * 下面每条都只在"开关真的插在调用点之前"时才成立：
 * <ol>
 *   <li>图片 off 后同一张封面图能传（驳回档位下本来是 1048）</li>
 *   <li>改回 enforce 后立刻重新被拦，不需要重启</li>
 *   <li>只关图片不碰文本：日记仍然被审成 reject</li>
 *   <li>非法枚举值在写库前被拒，不会留下一个"看起来关了"的坏值</li>
 * </ol>
 *
 * <p>配置是全局状态，{@link #restorePolicy()} 必须把两项都还原，否则后面跑的类会莫名其妙不审。
 */
@SpringBootTest(properties = "app.audit.mock-verdict=reject")
@Import(CapturingSmsConfig.class)
class FamilyCoverAuditPolicyE2ETest extends E2eSupport {

    /** 号段 1334000xxx 归本类独占（E2eSupport 号段登记表）。 */
    private static final String ADMIN_PHONE = "13340000001";
    private static final String COVER_PHONE = "13340000002";
    private static final String TEXT_PHONE = "13340000003";

    @AfterEach
    void restorePolicy() {
        jdbc.update("UPDATE system_config SET config_value = 'enforce' WHERE config_key = 'audit_image_mode'");
        jdbc.update("UPDATE system_config SET config_value = 'enforce' WHERE config_key = 'audit_text_mode'");
    }

    @Test
    @DisplayName("配置接口下发 enum 选项：值域与中文文案都由服务端给")
    void configListExposesEnumOptions() throws Exception {
        String admin = adminToken();

        String body = callAuth(
                org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/admin/config"),
                admin, null);
        List<String> values = JsonPath.read(body,
                "$.data[?(@.key == 'audit_image_mode')].options[*].value");
        List<String> labels = JsonPath.read(body,
                "$.data[?(@.key == 'audit_image_mode')].options[*].label");
        assertThat(values).containsExactly("enforce", "off");
        assertThat(labels).containsExactly("送审", "直接通过");
    }

    @Test
    @DisplayName("图片 off：驳回档位下封面图能传；改回 enforce 立刻恢复拦截")
    void imagePolicyOffLetsCoverThrough() throws Exception {
        String admin = adminToken();
        String token = login("policy-cover", COVER_PHONE);
        long familyId = createFamily(token, "策略开关家");

        String updated = callAuth(put("/api/admin/config"), admin,
                "{\"key\":\"audit_image_mode\",\"value\":\"off\"}");
        assertThat(JsonPath.<String>read(updated, "$.data.value")).isEqualTo("off");

        MvcResult ok = uploadCover(familyId, token);
        assertThat(ok.getResponse().getStatus()).isEqualTo(200);
        String okBody = ok.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(JsonPath.<Number>read(okBody, "$.data.fileId").longValue()).isPositive();
        assertThat(countAssets(familyId)).as("关审后应正常落资产行").isEqualTo(1);

        // 同一个端口实例，改回 enforce 后不需要重启就该重新拦
        callAuth(put("/api/admin/config"), admin,
                "{\"key\":\"audit_image_mode\",\"value\":\"enforce\"}");
        MvcResult blocked = uploadCover(familyId, token);
        assertThat(blocked.getResponse().getStatus()).isEqualTo(400);
        assertThat(JsonPath.<Integer>read(
                blocked.getResponse().getContentAsString(StandardCharsets.UTF_8), "$.code")).isEqualTo(1048);
        assertThat(countAssets(familyId)).as("被拦的图不该新增资产行").isEqualTo(1);
    }

    @Test
    @DisplayName("只关图片不影响文本：日记仍按 mock reject 落库")
    void textStillEnforcedWhenImageOff() throws Exception {
        String admin = adminToken();
        String token = login("policy-text", TEXT_PHONE);
        long familyId = createFamily(token, "文本仍审家");
        long childId = addChild(familyId, token, "小宝");

        callAuth(put("/api/admin/config"), admin,
                "{\"key\":\"audit_image_mode\",\"value\":\"off\"}");

        postDiary(familyId, token, childId, "正常标题", "正常正文", System.currentTimeMillis());
        long diaryId = jdbc.queryForObject(
                "SELECT id FROM diary WHERE family_id = ? ORDER BY id DESC LIMIT 1", Long.class, familyId);
        assertThat(awaitDiaryAudit(diaryId, "reject", 5000))
                .as("图片开关不该影响文本审核").isTrue();
    }

    @Test
    @DisplayName("非法枚举值：400/1039，库里仍是 enforce")
    void illegalEnumValueRejected() throws Exception {
        String admin = adminToken();

        MvcResult result = mvc.perform(put("/api/admin/config")
                        .contentType("application/json")
                        .content("{\"key\":\"audit_image_mode\",\"value\":\"disable\"}")
                        .header("Authorization", "Bearer " + admin))
                .andReturn();
        assertThat(result.getResponse().getStatus()).isEqualTo(400);
        assertThat(JsonPath.<Integer>read(
                result.getResponse().getContentAsString(StandardCharsets.UTF_8), "$.code")).isEqualTo(1039);

        assertThat(jdbc.queryForObject(
                "SELECT config_value FROM system_config WHERE config_key = 'audit_image_mode'", String.class))
                .isEqualTo("enforce");
    }

    // ------------------------------------------------------------------ helpers

    private String adminToken() throws Exception {
        String token = login("policy-admin", ADMIN_PHONE);
        long userId = userIdOf(token);
        Long roleId = jdbc.queryForObject(
                "SELECT id FROM sys_role WHERE role_code = 'ROLE_ADMIN' AND deleted_seq = 0", Long.class);
        Integer has = jdbc.queryForObject("SELECT COUNT(*) FROM sys_user_role "
                + "WHERE user_id = ? AND role_id = ? AND deleted_seq = 0", Integer.class, userId, roleId);
        if (has == null || has == 0) {
            jdbc.update("INSERT INTO sys_user_role(user_id, role_id, granted_at, deleted_seq) "
                    + "VALUES (?, ?, ?, 0)", userId, roleId, System.currentTimeMillis());
        }
        return token;
    }

    private int countAssets(long familyId) {
        return jdbc.queryForObject(
                "SELECT COUNT(*) FROM file_asset WHERE family_id = ?", Integer.class, familyId);
    }

    private MvcResult uploadCover(long familyId, String token) throws Exception {
        BufferedImage image = new BufferedImage(4, 3, BufferedImage.TYPE_INT_RGB);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(image, "png", out);
        MockMultipartFile part = new MockMultipartFile("file", "cover.png", "image/png", out.toByteArray());
        return mvc.perform(multipart("/api/families/" + familyId + "/files/images")
                        .file(part)
                        .param("purpose", "profile")
                        .header("Authorization", "Bearer " + token))
                .andReturn();
    }
}
