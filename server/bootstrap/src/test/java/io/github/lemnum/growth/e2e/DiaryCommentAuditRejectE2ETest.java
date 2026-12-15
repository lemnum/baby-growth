package io.github.lemnum.growth.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.jayway.jsonpath.JsonPath;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

/**
 * 评论的审核驳回分支（{@code app.audit.mock-verdict=reject}）。
 *
 * <p><b>与日记相同的部分</b>：驳回不删数据、只有作者看得见。
 * <b>不同的部分</b>：评论落库时就带 {@code auditing}，驳回后变 {@code reject}，
 * 而不是"先放出来再说"——违规评论传播一秒就够，而作者本人不该因为等审核就看不到自己刚发的话。
 *
 * <p>三条要盯的规则：
 * <ol>
 *   <li><b>落库但不可见</b>：家人看不到，作者看得到（带"审核中/未通过"标记）</li>
 *   <li><b>计数不含待审</b>：别人看到"3 条评论"却只显示 2 条，数量本身就是泄漏</li>
 *   <li><b>表情不送审</b>：白名单编码没有可审的内容，在这个"全部驳回"的容器里照样发得出去</li>
 * </ol>
 *
 * <p>手机号独占 {@code 13182000xxx} 段。
 */
@SpringBootTest(properties = "app.audit.mock-verdict=reject")
@Import(CapturingSmsConfig.class)
class DiaryCommentAuditRejectE2ETest extends E2eSupport {

    @Test
    @DisplayName("评论被驳回：接口 200，落库待审，后台回填 reject 且不计入 comment_count")
    void rejectedCommentStaysHiddenFromFamily() throws Exception {
        String token = login("mock:openid-cmt-reject", "13182000001");
        long familyId = createFamily(token, "驳回评论的家");
        long childId = addChild(familyId, token, "果果");
        // 日记在这个容器里也会被驳回（发不出去），所以直接造一条 pass 的：
        // 本轮要验证的是评论，不该被"日记也发不出来"卡住
        long diaryId = insertPassedDiary(familyId, childId, userIdOf(token));

        String base = "/api/families/" + familyId + "/diaries/" + diaryId;
        String created = callExpect(post(base + "/comments"), 200, token,
                "{\"contentType\":\"text\",\"content\":\"这句会被拦\"}");
        // mock 驳回在后台几乎瞬间完成，而 postComment 排队后会重新读一次评论拼响应：
        // 响应里的 auditStatus 可能是 auditing，也可能已经是 reject（与 DiaryInteractionE2ETest 同一竞态）。
        // 这里不钉瞬时值，"最终必被驳回"由下面的 awaitCommentAudit 确定性验证
        assertThat(JsonPath.<String>read(created, "$.data.comment.auditStatus"))
                .isIn("auditing", "reject");
        long commentId = JsonPath.<Number>read(created, "$.data.comment.id").longValue();

        // 后台回填驳回
        awaitCommentAudit(commentId, "reject", 5000);

        // 记录还在（不是删掉），只是永远不会对家人可见
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM diary_comment WHERE diary_id = ?", Integer.class, diaryId))
                .isEqualTo(1);
        assertThat(jdbc.queryForObject(
                "SELECT comment_count FROM diary WHERE id = ?", Integer.class, diaryId))
                .as("被驳回的评论不该计入数量").isZero();

        // 作者看得到自己那条，且带着驳回原因（不然会以为发丢了）
        String list = callAuth(get(base + "/comments"), token, null);
        assertThat(JsonPath.<List<String>>read(list, "$.data[*].auditStatus")).containsExactly("reject");
        assertThat(JsonPath.<String>read(list, "$.data[0].auditReason")).isNotBlank();
    }

    @Test
    @DisplayName("表情评论不送审：驳回容器里照样能发出去，且立刻计入数量")
    void emojiCommentSkipsAudit() throws Exception {
        String token = login("mock:openid-cmt-reject-emoji", "13182000002");
        long familyId = createFamily(token, "表情评论的家");
        long childId = addChild(familyId, token, "果果");
        long diaryId = insertPassedDiary(familyId, childId, userIdOf(token));

        String created = callAuth(post("/api/families/" + familyId + "/diaries/" + diaryId + "/comments"),
                token, "{\"contentType\":\"emoji\",\"content\":\"[heart]\"}");
        assertThat(JsonPath.<String>read(created, "$.data.comment.content")).isEqualTo("[heart]");
        assertThat(JsonPath.<String>read(created, "$.data.comment.auditStatus")).isEqualTo("normal");
        assertThat(JsonPath.<Number>read(created, "$.data.commentCount").intValue()).isEqualTo(1);
    }

    /**
     * 绕过审核直接落一条 {@code pass} 的日记。
     *
     * <p>不调发布接口是因为这个容器的裁决是"全部驳回"，发布后要等异步回填才 reject；
     * 而把裁决改成按内容区分需要给假实现加测试钩子，收益不抵成本。
     *
     * <p>分段审核状态一起写成 {@code pass}：只写总状态会让 {@code refreshAudit}
     * 在下次图片变动时把它算回 auditing（新列默认值虽是 pass，但显式写更不容易出错）。
     */
    private long insertPassedDiary(long familyId, long childId, long authorUserId) {
        long now = System.currentTimeMillis();
        long memberId = jdbc.queryForObject(
                "SELECT id FROM family_member WHERE family_id = ? AND user_id = ?",
                Long.class, familyId, authorUserId);
        jdbc.update("INSERT INTO diary(family_id, child_id, author_member_id, author_user_id, "
                        + "title, text_content, image_count, like_count, comment_count, post_time, "
                        + "status, audit_status, edit_count, created_at, deleted_seq, "
                        + "title_audit_status, text_audit_status) "
                        + "VALUES (?, ?, ?, ?, '测试', '正文', 0, 0, 0, ?, 'normal', 'pass', 0, ?, 0, "
                        + "'pass', 'pass')",
                familyId, childId, memberId, authorUserId, now, now);
        return jdbc.queryForObject("SELECT last_insert_rowid()", Long.class);
    }
}
