package io.github.lemnum.growth.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

/**
 * 审核未出结果分支（{@code app.audit.mock-verdict=auditing}）。
 *
 * <p>这一态最容易被漏掉（03 §6 也这么说）：只做"通过/失败"两种，
 * 审核接口一慢，用户就只能看着转圈或者收到一句"失败"。
 *
 * <p>正确行为是：<b>发布成功返回 200</b>（内容已存储，不能让人白传），
 * 但只有作者看得到，并带"审核中"角标；此时不允许编辑（结果还没回来，改了会错位）。
 */
@SpringBootTest(properties = "app.audit.mock-verdict=auditing")
@Import(CapturingSmsConfig.class)
class DiaryAuditPendingE2ETest extends E2eSupport {

    @Test
    @DisplayName("审核超时：返回 200 + auditing，仅作者可见，期间不许编辑")
    void pendingDiaryIsStoredButHidden() throws Exception {
        String authorToken = login("mock:openid-pending-author", "13910003333");
        long familyId = createFamily(authorToken, "待审的家");
        long childId = addChild(familyId, authorToken, "小满");

        String parentToken = login("mock:openid-pending-parent", "13910004444");
        joinAsParent(familyId, userIdOf(parentToken));

        String body = callAuth(post("/api/families/" + familyId + "/diaries"), authorToken,
                "{\"childId\":" + childId + ",\"title\":\"审核中的\",\"content\":\"正文\"}");
        long diaryId = JsonPath.<Number>read(body, "$.data.diaryId").longValue();
        assertThat(JsonPath.<String>read(body, "$.data.auditStatus"))
                .as("超时不是失败：内容已存下，状态如实告诉前端").isEqualTo("auditing");

        String mine = callAuth(get("/api/families/" + familyId + "/diaries/" + diaryId), authorToken, null);
        assertThat(JsonPath.<String>read(mine, "$.data.auditStatus")).isEqualTo("auditing");
        assertThat(JsonPath.<Boolean>read(mine, "$.data.canEdit"))
                .as("审核中不给编辑入口").isFalse();

        String hidden = callExpect(get("/api/families/" + familyId + "/diaries/" + diaryId),
                404, parentToken, null);
        assertThat(JsonPath.<Integer>read(hidden, "$.code")).isEqualTo(4006);

        String conflict = callExpect(put("/api/families/" + familyId + "/diaries/" + diaryId),
                409, authorToken, "{\"title\":\"抢先改\",\"content\":\"x\"}");
        assertThat(JsonPath.<Integer>read(conflict, "$.code")).isEqualTo(5003);
    }
}
