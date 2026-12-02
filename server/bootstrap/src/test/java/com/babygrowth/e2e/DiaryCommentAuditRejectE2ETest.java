package com.babygrowth.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

/**
 * 评论的审核驳回分支（{@code app.audit.mock-verdict=reject}）。
 *
 * <p>与日记的驳回<b>处理方式刻意不同</b>：
 * <ul>
 *   <li>日记驳回 → <b>记录保留</b>（{@code audit_status='reject'}），只有作者可见、可改写重提。
 *       一段图文写了几分钟，直接丢掉是不可接受的。</li>
 *   <li>评论驳回 → <b>不落库</b>，直接 400/1014。评论只有一句话，重打一遍成本极低；
 *       而落库要回填就得给 {@code diary_comment} 加审核状态列 + 改可见性 SQL + 加超时任务，
 *       收益不抵成本。</li>
 * </ul>
 *
 * <p>另一个要盯的点：<b>表情评论不送审</b>。它是白名单格式的编码，不是自由文本，
 * 送过去只会拿到恒定的"通过"。所以在这个"全部驳回"的容器里，表情仍然必须能发出去——
 * 如果它也 1014，说明送审逻辑把表情当成了文本。
 *
 * <p>手机号独占 {@code 13180000xxx} 段。
 */
@SpringBootTest(properties = "app.audit.mock-verdict=reject")
@Import(CapturingSmsConfig.class)
class DiaryCommentAuditRejectE2ETest extends E2eSupport {

    @Test
    @DisplayName("评论被驳回：400/1014 且不落库，comment_count 不动")
    void rejectedCommentIsNotPersisted() throws Exception {
        String token = login("mock:openid-cmt-reject", "13180000001");
        long familyId = createFamily(token, "驳回评论的家");
        long childId = addChild(familyId, token, "果果");
        // 日记在这个容器里也会被驳回（发不出去），所以直接造一条 pass 的：
        // 本轮要验证的是评论，不该被"日记也发不出来"卡住
        long diaryId = insertPassedDiary(familyId, childId, userIdOf(token));

        String base = "/api/families/" + familyId + "/diaries/" + diaryId;
        String rejected = callExpect(post(base + "/comments"), 400, token,
                "{\"contentType\":\"text\",\"content\":\"这句会被拦\"}");
        assertThat(JsonPath.<Integer>read(rejected, "$.code")).isEqualTo(1014);
        assertThat(JsonPath.<String>read(rejected, "$.message")).isNotBlank();

        // 不落库：评论行 0 条，计数还是 0
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM diary_comment WHERE diary_id = ?", Integer.class, diaryId))
                .isZero();
        assertThat(jdbc.queryForObject(
                "SELECT comment_count FROM diary WHERE id = ?", Integer.class, diaryId)).isZero();
    }

    @Test
    @DisplayName("表情评论不送审：驳回容器里照样能发出去")
    void emojiCommentSkipsAudit() throws Exception {
        String token = login("mock:openid-cmt-reject-emoji", "13180000002");
        long familyId = createFamily(token, "表情评论的家");
        long childId = addChild(familyId, token, "果果");
        long diaryId = insertPassedDiary(familyId, childId, userIdOf(token));

        String created = callAuth(post("/api/families/" + familyId + "/diaries/" + diaryId + "/comments"),
                token, "{\"contentType\":\"emoji\",\"content\":\"[heart]\"}");
        assertThat(JsonPath.<String>read(created, "$.data.comment.content")).isEqualTo("[heart]");
        assertThat(JsonPath.<Number>read(created, "$.data.commentCount").intValue()).isEqualTo(1);
    }

    /**
     * 绕过审核直接落一条 {@code pass} 的日记。
     *
     * <p>不调发布接口是因为这个容器的裁决是"全部驳回"，发布必然 400/1014；
     * 而把裁决改成按内容区分需要给假实现加测试钩子，收益不抵成本。
     */
    private long insertPassedDiary(long familyId, long childId, long authorUserId) {
        long now = System.currentTimeMillis();
        long memberId = jdbc.queryForObject(
                "SELECT id FROM family_member WHERE family_id = ? AND user_id = ?",
                Long.class, familyId, authorUserId);
        jdbc.update("INSERT INTO diary(family_id, child_id, author_member_id, author_user_id, "
                        + "title, text_content, image_count, like_count, comment_count, post_time, "
                        + "status, audit_status, edit_count, created_at, deleted_seq) "
                        + "VALUES (?, ?, ?, ?, '测试', '正文', 0, 0, 0, ?, 'normal', 'pass', 0, ?, 0)",
                familyId, childId, memberId, authorUserId, now, now);
        return jdbc.queryForObject("SELECT last_insert_rowid()", Long.class);
    }
}
