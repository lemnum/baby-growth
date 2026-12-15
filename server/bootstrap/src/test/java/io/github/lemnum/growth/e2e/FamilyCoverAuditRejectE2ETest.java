package io.github.lemnum.growth.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import com.jayway.jsonpath.JsonPath;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MvcResult;

/**
 * 档案图上传的同步审核：驳回分支（{@code app.audit.mock-verdict=reject}）。
 *
 * <p>裁决在容器启动时注入，所以单独一个容器，不在代码里留测试钩子。
 * 新语义：<b>审核发生在上传、落盘之前</b>。档案图（封面、头像、背景）没有
 * "仅作者可见"的中间态，审核不过接口直接报错，服务端连 file_asset 行都不该有。
 */
@SpringBootTest(properties = "app.audit.mock-verdict=reject")
@Import(CapturingSmsConfig.class)
class FamilyCoverAuditRejectE2ETest extends E2eSupport {

    @Test
    @DisplayName("封面图上传驳回：400/1048，不落盘、不记资产行")
    void rejectedCoverUploadLeavesNothingBehind() throws Exception {
        String token = login("mock:openid-cover-reject", "13920000001");
        long familyId = createFamily(token, "审核驳回家");

        MvcResult result = uploadResult(familyId, token, "profile");
        assertThat(result.getResponse().getStatus()).isEqualTo(400);
        String body = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(JsonPath.<Integer>read(body, "$.code")).isEqualTo(1048);
        assertThat(JsonPath.<String>read(body, "$.message")).isNotBlank();

        // 核心：审核在 store() 之前，非 PASS 连盘都不写、资产行也不插
        Integer assets = jdbc.queryForObject(
                "SELECT COUNT(*) FROM file_asset WHERE family_id = ?", Integer.class, familyId);
        assertThat(assets).as("驳回的图不该留下资产行").isZero();

        String detail = callAuth(get("/api/families/" + familyId), token, null);
        assertThat(JsonPath.<Object>read(detail, "$.data.coverFileId")).isNull();
    }

    @Test
    @DisplayName("宝宝头像上传同样走同步审核：驳回也不落盘")
    void rejectedAvatarUploadLeavesNothingBehind() throws Exception {
        String token = login("mock:openid-avatar-reject", "13920000004");
        long familyId = createFamily(token, "头像驳回家");
        addChild(familyId, token, "小宝");

        MvcResult result = uploadResult(familyId, token, "profile");
        assertThat(result.getResponse().getStatus()).isEqualTo(400);
        String body = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(JsonPath.<Integer>read(body, "$.code")).isEqualTo(1048);
        Integer assets = jdbc.queryForObject(
                "SELECT COUNT(*) FROM file_asset WHERE family_id = ?", Integer.class, familyId);
        assertThat(assets).isZero();
    }

    @Test
    @DisplayName("日记图上传不审：驳回档位下照样拿到 fileId（发布时才审）")
    void diaryUploadStillPassesBeforePublish() throws Exception {
        String token = login("mock:openid-diary-reject", "13920000005");
        long familyId = createFamily(token, "日记上传家");

        MvcResult result = uploadResult(familyId, token, "diary");
        assertThat(result.getResponse().getStatus()).isEqualTo(200);
        String body = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(JsonPath.<Number>read(body, "$.data.fileId").longValue()).isPositive();
    }

    @Test
    @DisplayName("只改名不上传图：不送审，驳回档位下照样能存")
    void renameDoesNotTriggerImageAudit() throws Exception {
        String token = login("mock:openid-cover-rename", "13920000002");
        long familyId = createFamily(token, "只改名家");

        String updated = callAuth(put("/api/families/" + familyId), token, "{\"name\":\"新名字\"}");
        assertThat(JsonPath.<String>read(updated, "$.data.name")).isEqualTo("新名字");
    }

    private MvcResult uploadResult(long familyId, String token, String purpose) throws Exception {
        BufferedImage image = new BufferedImage(4, 3, BufferedImage.TYPE_INT_RGB);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(image, "png", out);
        MockMultipartFile part = new MockMultipartFile("file", "cover.png", "image/png", out.toByteArray());
        return mvc.perform(multipart("/api/families/" + familyId + "/files/images")
                        .file(part)
                        .param("purpose", purpose)
                        .header("Authorization", "Bearer " + token))
                .andReturn();
    }
}
