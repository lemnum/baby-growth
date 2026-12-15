package io.github.lemnum.growth.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

/**
 * 审核配额的 HTTP 边界：额度用尽之后<b>不该拦住用户</b>，只是不再送审。
 *
 * <p>这个用例的断言方向被推翻过一次，值得记下来。最早的设计是"超限 → 429 + 不落库"，
 * 但用户写了一整段内容什么都没存下才是最糟的结局；正确降级是"照常落库、停在待审、
 * 一次外部调用都不发"。所以这里断言的是<b>200 + auditing + 落库</b>，
 * 而不是 429。
 *
 * <p>为什么不在单测里了事：{@code AuditQuotaTest} 只证明"这个类算得对"，
 * 证明不了"调用点用的就是它"。漏掉一个入口的表现是账单悄悄上涨，没有任何报错，
 * 所以必须从 HTTP 打进去才看得见。
 *
 * <p>文本上限压到 2，图片设 0（不限）—— 这个用例只关心文本池，
 * 而一条日记要审标题 + 正文两段（{@code postDiaryId} 默认带正文），所以"一条刚好、第二条不够"。
 * 手机号独占 {@code 13193000xxx} 段。
 */
@SpringBootTest(properties = {
        "app.audit.daily-text-limit=2",
        "app.audit.daily-image-limit=0"
})
class AuditQuotaE2ETest extends E2eSupport {

    private static final String OPENID = "openid-audit-quota";
    // 独占号段见 E2eSupport 的分配表；不要复用 ChildProfile / FamilyProfile 的号，
    // 撞号会让先跑的类建号、后跑的类变成"老账号登录"，把各自的用例前提冲掉
    private static final String PHONE = "13193000001";

    @Test
    @DisplayName("额度用尽：日记与评论照样落库，只是停在待审、不再送审")
    void exhaustedQuotaKeepsContentPending() throws Exception {
        String token = login(OPENID, PHONE);
        long familyId = createFamily(token, "配额测试的家");
        long childId = addChild(familyId, token, "果果");

        // ---------- 第 1 条：额度内，正常送审 ----------
        long diaryId = postDiaryId(familyId, token, childId, "第一条", null);

        // 异步审核真的会回填：等到 pass，证明"后台在跑"不是一句空话
        assertThat(awaitAuditStatus(diaryId, "pass", 5000))
                .as("第一条日记应在异步审核后变成 pass")
                .isTrue();

        // ---------- 第 2 条：额度已用尽 ----------
        String posted = callExpect(post("/api/families/" + familyId + "/diaries"), 200, token,
                "{\"childId\":" + childId + ",\"title\":\"第二条\",\"content\":\"正文\","
                        + "\"requestId\":\"quota-over-limit\"}");
        assertThat(JsonPath.<String>read(posted, "$.data.auditStatus")).isEqualTo("auditing");

        // 用户的内容在库里：这正是"配额不拦发布"的证据
        Integer diaries = jdbc.queryForObject(
                "SELECT COUNT(*) FROM diary WHERE family_id = ? AND deleted_seq = 0",
                Integer.class, familyId);
        assertThat(diaries).isEqualTo(2);

        // 标题永远停在待审：没有送审，就不会有人给它结论
        String titleStatus = jdbc.queryForObject(
                "SELECT title_audit_status FROM diary WHERE family_id = ? AND title = ?", String.class,
                familyId, "第二条");
        assertThat(titleStatus).isEqualTo("auditing");

        // ---------- 评论走同一个池子：同样落库、同样待审 ----------
        String comment = callExpect(
                post("/api/families/" + familyId + "/diaries/" + diaryId + "/comments"), 200, token,
                "{\"contentType\":\"text\",\"content\":\"这条也应该停在待审\"}");
        assertThat(JsonPath.<String>read(comment, "$.data.comment.auditStatus")).isEqualTo("auditing");

        // 待审评论不进计数：别人看到"1 条评论"却只有 0 条可读，数量本身就是泄漏
        Integer normalComments = jdbc.queryForObject(
                "SELECT COUNT(*) FROM diary_comment WHERE diary_id = ? AND status = 'normal'",
                Integer.class, diaryId);
        assertThat(normalComments).isZero();

        Integer pendingComments = jdbc.queryForObject(
                "SELECT COUNT(*) FROM diary_comment WHERE diary_id = ? AND status = 'auditing'",
                Integer.class, diaryId);
        assertThat(pendingComments).isEqualTo(1);
    }

    /** 轮询等异步结果。比 sleep 固定时长稳：机器慢的时候不会假失败。 */
    private boolean awaitAuditStatus(long diaryId, String expected, long timeoutMillis)
            throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMillis;
        while (System.currentTimeMillis() < deadline) {
            String status = jdbc.queryForObject(
                    "SELECT audit_status FROM diary WHERE id = ?", String.class, diaryId);
            if (expected.equals(status)) {
                return true;
            }
            Thread.sleep(50);
        }
        return false;
    }
}
