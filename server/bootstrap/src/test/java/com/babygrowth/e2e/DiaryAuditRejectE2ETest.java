package com.babygrowth.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import com.jayway.jsonpath.JsonPath;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

/**
 * 审核驳回分支（{@code app.audit.mock-verdict=reject}）。
 *
 * <p>单独一个类是因为裁决是**容器启动时注入**的：同一个 Spring 容器里改不了。
 * 用 {@code properties} 换个容器比在代码里留测试钩子干净。
 *
 * <p>要验证的核心不是"驳回"本身，而是驳回之后的三条规则：
 * <ol>
 *   <li>记录<b>保留</b>，不是删掉——否则用户写完的东西一提交就没了</li>
 *   <li>只有作者看得到（时间轴与详情都是），家人看不到</li>
 *   <li>作者可以改，改完重新审（这里仍然驳回，因为裁决没变）</li>
 * </ol>
 */
@SpringBootTest(properties = "app.audit.mock-verdict=reject")
@Import(CapturingSmsConfig.class)
class DiaryAuditRejectE2ETest extends E2eSupport {

    @Test
    @DisplayName("审核驳回：返回 400/1014，记录保留且仅作者可见")
    void rejectedDiaryStaysVisibleToAuthorOnly() throws Exception {
        String authorToken = login("mock:openid-reject-author", "13910001111");
        long familyId = createFamily(authorToken, "驳回的家");
        long childId = addChild(familyId, authorToken, "小宝");

        String parentToken = login("mock:openid-reject-parent", "13910002222");
        joinAsParent(familyId, userIdOf(parentToken));

        String requestId = "req-reject-0001";
        String rejected = callExpect(post("/api/families/" + familyId + "/diaries"), 400, authorToken,
                "{\"childId\":" + childId + ",\"title\":\"被驳回的\",\"content\":\"正文\","
                        + "\"requestId\":\"" + requestId + "\"}");
        assertThat(JsonPath.<Integer>read(rejected, "$.code")).isEqualTo(1014);
        assertThat(JsonPath.<String>read(rejected, "$.message")).isNotBlank();

        // 记录还在，状态是 reject（不是被删）
        Long diaryId = jdbc.queryForObject(
                "SELECT id FROM diary WHERE child_id = ? AND title = '被驳回的'", Long.class, childId);
        assertThat(diaryId).isNotNull();
        assertThat(jdbc.queryForObject("SELECT audit_status FROM diary WHERE id = ?", String.class, diaryId))
                .isEqualTo("reject");
        assertThat(jdbc.queryForObject("SELECT deleted_seq FROM diary WHERE id = ?", Long.class, diaryId))
                .isZero();

        // 作者看得到，且明确标记"可编辑"
        String mine = callAuth(get("/api/families/" + familyId + "/diaries/" + diaryId), authorToken, null);
        assertThat(JsonPath.<String>read(mine, "$.data.auditStatus")).isEqualTo("reject");
        assertThat(JsonPath.<String>read(mine, "$.data.auditRejectReason")).isNotBlank();
        assertThat(JsonPath.<Boolean>read(mine, "$.data.canEdit")).isTrue();

        // 家人看不到：时间轴里没有，详情直接 404（与时间轴同一条可见性条件）
        String parentTimeline = callAuth(get("/api/families/" + familyId + "/diaries?childId=" + childId),
                parentToken, null);
        assertThat(JsonPath.<List<?>>read(parentTimeline, "$.data")).isEmpty();
        String hidden = callExpect(get("/api/families/" + familyId + "/diaries/" + diaryId),
                404, parentToken, null);
        assertThat(JsonPath.<Integer>read(hidden, "$.code")).isEqualTo(4006);

        // 作者自己的时间轴里能看到（前端要显示"未通过"角标，不能让人以为没发出去）
        String authorTimeline = callAuth(get("/api/families/" + familyId + "/diaries?childId=" + childId),
                authorToken, null);
        assertThat(JsonPath.<List<String>>read(authorTimeline, "$.data[*].title")).containsExactly("被驳回的");

        // 同一个 requestId 重试：不能假装成功，仍然 1014（幂等只保证不新建一条）
        String retry = callExpect(post("/api/families/" + familyId + "/diaries"), 400, authorToken,
                "{\"childId\":" + childId + ",\"title\":\"被驳回的\",\"content\":\"正文\","
                        + "\"requestId\":\"" + requestId + "\"}");
        assertThat(JsonPath.<Integer>read(retry, "$.code")).isEqualTo(1014);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM diary WHERE child_id = ?", Integer.class, childId))
                .as("重试不能再落一条").isEqualTo(1);

        // 编辑重提：裁决仍是 reject，所以还是 1014；但内容确实改了、editCount 加了
        String edited = callExpect(put("/api/families/" + familyId + "/diaries/" + diaryId),
                400, authorToken, "{\"title\":\"改过再试\",\"content\":\"改过的正文\"}");
        assertThat(JsonPath.<Integer>read(edited, "$.code")).isEqualTo(1014);
        assertThat(jdbc.queryForObject("SELECT title FROM diary WHERE id = ?", String.class, diaryId))
                .isEqualTo("改过再试");
        assertThat(jdbc.queryForObject("SELECT edit_count FROM diary WHERE id = ?", Integer.class, diaryId))
                .isEqualTo(1);
    }
}
