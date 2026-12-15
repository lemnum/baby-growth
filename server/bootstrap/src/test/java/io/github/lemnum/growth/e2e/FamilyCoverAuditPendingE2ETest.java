package io.github.lemnum.growth.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;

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
 * 档案图上传的同步审核：未出结果分支（{@code app.audit.mock-verdict=auditing}）。
 *
 * <p>日记可以停在 auditing（只有作者看得见），档案图没有这个状态——一旦写进
 * {@code child.*_file_id} / {@code family.cover_file_id} 全家都能看见。所以 PENDING
 * 也必须拒绝上传、不落盘，绝不能把"还没结论"翻译成"通过"。
 */
@SpringBootTest(properties = "app.audit.mock-verdict=auditing")
@Import(CapturingSmsConfig.class)
class FamilyCoverAuditPendingE2ETest extends E2eSupport {

    @Test
    @DisplayName("封面图审核未出结果：400/1049，不落盘、不记资产行")
    void pendingCoverUploadLeavesNothingBehind() throws Exception {
        String token = login("mock:openid-cover-pending", "13920000003");
        long familyId = createFamily(token, "审核待定家");

        MvcResult result = uploadResult(familyId, token);
        assertThat(result.getResponse().getStatus()).isEqualTo(400);
        String body = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(JsonPath.<Integer>read(body, "$.code")).isEqualTo(1049);

        Integer assets = jdbc.queryForObject(
                "SELECT COUNT(*) FROM file_asset WHERE family_id = ?", Integer.class, familyId);
        assertThat(assets).as("没结论的图不该落盘").isZero();
    }

    private MvcResult uploadResult(long familyId, String token) throws Exception {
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
