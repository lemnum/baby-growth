package io.github.lemnum.growth.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import com.jayway.jsonpath.JsonPath;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 点赞与评论（03 §3、§2.4）。
 *
 * <p>按"每个决定都有一个必错的实现方式"来组织：
 * <ol>
 *   <li><b>幂等</b>：点两次必须是 1 个赞，不是 2 个。写入靠 {@code INSERT OR IGNORE} 兜底，
 *       不能靠"先查再插"——两者之间的窗口足够两个请求都查到"没赞过"</li>
 *   <li><b>计数不漂移</b>：取消到 0 之后再取消不能变成 -1；删日记再恢复，计数必须原样回来</li>
 *   <li><b>点赞无开关</b>：家庭把能关的都关了，点赞仍然可用（它不产生内容）</li>
 *   <li><b>引用是快照</b>：被引评论删了，引用处仍然显示原话</li>
 *   <li><b>权限对称</b>：删别人评论只有创建者能做；自己删自己的受 {@code comment.delete.own}</li>
 * </ol>
 *
 * <p>手机号独占 {@code 13172000xxx} 段（E2eSupport 里有分配表）。
 */
class DiaryInteractionE2ETest extends E2eSupport {

    // ------------------------------------------------------------------ 点赞

    @Test
    @DisplayName("点赞幂等：连点两次只有一个赞，计数不会 +2")
    void likeIsIdempotent() throws Exception {
        String token = login("mock:openid-like-idem", "13172000001");
        long familyId = createFamily(token, "点赞的家");
        long childId = addChild(familyId, token, "果果");
        long diaryId = postDiaryId(familyId, token, childId, "第一条", null);
        String base = "/api/families/" + familyId + "/diaries/" + diaryId;

        String first = callAuth(post(base + "/like"), token, null);
        assertThat(JsonPath.<Boolean>read(first, "$.data.liked")).isTrue();
        assertThat(JsonPath.<Number>read(first, "$.data.likeCount").intValue()).isEqualTo(1);

        String again = callAuth(post(base + "/like"), token, null);
        assertThat(JsonPath.<Boolean>read(again, "$.data.liked")).isTrue();
        // 这一条是整轮最重要的断言：快速连点两次"看起来像成功了"，但计数必须还是 1
        assertThat(JsonPath.<Number>read(again, "$.data.likeCount").intValue()).isEqualTo(1);

        assertThat(jdbc.queryForObject(
                "SELECT like_count FROM diary WHERE id = ?", Integer.class, diaryId)).isEqualTo(1);
        // 逻辑删除的历史行不能残留：deleted_seq=0 的只有一行
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM diary_like WHERE diary_id = ? AND deleted_seq = 0",
                Integer.class, diaryId)).isEqualTo(1);
    }

    @Test
    @DisplayName("取消点赞：重复取消不出现负数，再点赞能重新加回来")
    void unlikeNeverGoesNegative() throws Exception {
        String token = login("mock:openid-like-unlike", "13172000002");
        long familyId = createFamily(token, "取消点赞的家");
        long childId = addChild(familyId, token, "果果");
        long diaryId = postDiaryId(familyId, token, childId, "第一条", null);
        String base = "/api/families/" + familyId + "/diaries/" + diaryId;

        callAuth(post(base + "/like"), token, null);

        String removed = callAuth(delete(base + "/like"), token, null);
        assertThat(JsonPath.<Boolean>read(removed, "$.data.liked")).isFalse();
        assertThat(JsonPath.<Number>read(removed, "$.data.likeCount").intValue()).isZero();

        String removedAgain = callAuth(delete(base + "/like"), token, null);
        // 3 次取消不能把数送到 -2；SQL 里用的是 MAX(like_count - 1, 0)
        assertThat(JsonPath.<Number>read(removedAgain, "$.data.likeCount").intValue()).isZero();
        assertThat(jdbc.queryForObject(
                "SELECT like_count FROM diary WHERE id = ?", Integer.class, diaryId)).isZero();

        // 点—取—点：deleted_seq 写的是自身 id，所以第二次插入不会撞唯一键
        String relike = callAuth(post(base + "/like"), token, null);
        assertThat(JsonPath.<Number>read(relike, "$.data.likeCount").intValue()).isEqualTo(1);
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM diary_like WHERE diary_id = ? AND deleted_seq <> 0",
                Integer.class, diaryId)).isEqualTo(1);

        // 详情里的 likedByMe 跟着走，前端不用再拉一次点赞人列表
        String detail = callAuth(get(base), token, null);
        assertThat(JsonPath.<Boolean>read(detail, "$.data.likedByMe")).isTrue();
        assertThat(JsonPath.<Number>read(detail, "$.data.likeCount").intValue()).isEqualTo(1);
    }

    @Test
    @DisplayName("两人点赞后一人取消：计数与点赞人列表都按真实状态给")
    void likeListShowsEveryone() throws Exception {
        String ownerToken = login("mock:openid-like-owner", "13172000003");
        long familyId = createFamily(ownerToken, "两个人的家");
        long childId = addChild(familyId, ownerToken, "果果");
        long diaryId = postDiaryId(familyId, ownerToken, childId, "第一条", null);
        String base = "/api/families/" + familyId + "/diaries/" + diaryId;

        String parentToken = login("mock:openid-like-parent", "13172000004");
        joinAsParent(familyId, userIdOf(parentToken));
        jdbc.update("UPDATE sys_user SET nickname = '妈妈' WHERE id = ?", userIdOf(parentToken));

        callAuth(post(base + "/like"), ownerToken, null);
        String both = callAuth(post(base + "/like"), parentToken, null);
        assertThat(JsonPath.<Number>read(both, "$.data.likeCount").intValue()).isEqualTo(2);

        List<Map<String, Object>> likes = JsonPath.read(
                callAuth(get(base + "/likes"), parentToken, null), "$.data");
        assertThat(likes).hasSize(2);
        // 先点的在前（created_at ASC）
        assertThat(((Number) likes.get(0).get("userId")).longValue())
                .isEqualTo(userIdOf(ownerToken));
        assertThat(likes.get(1).get("nickname")).isEqualTo("妈妈");
        assertThat(likes.get(1).get("mine")).isEqualTo(true);
        assertThat(likes.get(0).get("mine")).isEqualTo(false);

        String afterCancel = callAuth(delete(base + "/like"), ownerToken, null);
        assertThat(JsonPath.<Number>read(afterCancel, "$.data.likeCount").intValue()).isEqualTo(1);
    }

    @Test
    @DisplayName("已退出成员的点赞保留：人走了赞还在，昵称照显示")
    void likeListKeepsExitedMember() throws Exception {
        String ownerToken = login("mock:openid-like-exit-owner", "13172000005");
        long familyId = createFamily(ownerToken, "退出成员的家");
        long childId = addChild(familyId, ownerToken, "果果");
        long diaryId = postDiaryId(familyId, ownerToken, childId, "第一条", null);
        String base = "/api/families/" + familyId + "/diaries/" + diaryId;

        String parentToken = login("mock:openid-like-exit-parent", "13172000006");
        long parentUserId = userIdOf(parentToken);
        joinAsParent(familyId, parentUserId);
        jdbc.update("UPDATE sys_user SET nickname = '奶奶' WHERE id = ?", parentUserId);
        callAuth(post(base + "/like"), parentToken, null);

        // 直接改成员状态，模拟"已退出"
        jdbc.update("UPDATE family_member SET status = 'left' WHERE family_id = ? AND user_id = ?",
                familyId, parentUserId);

        List<Map<String, Object>> likes = JsonPath.read(
                callAuth(get(base + "/likes"), ownerToken, null), "$.data");
        // 内连接（JOIN family_member ... AND status='active'）会让这条赞人间蒸发，
        // 于是"1 个赞"变成一个空列表，计数却还是 1
        assertThat(likes).hasSize(1);
        assertThat(likes.get(0).get("nickname")).isEqualTo("奶奶");
    }

    @Test
    @DisplayName("点赞受 diary.like 约束：关掉后点不了，但已经点过的还能取消")
    void likeFollowsSwitchButUnlikeDoesNot() throws Exception {
        String ownerToken = login("mock:openid-like-switch", "13172000007");
        long familyId = createFamily(ownerToken, "关闭开关的家");
        long childId = addChild(familyId, ownerToken, "果果");
        long diaryId = postDiaryId(familyId, ownerToken, childId, "第一条", null);

        String parentToken = login("mock:openid-like-switch-parent", "13172000008");
        joinAsParent(familyId, userIdOf(parentToken));

        // 先让家长点上一个赞：后面要验"开关关掉后已经点过的还能撤"
        callAuth(post("/api/families/" + familyId + "/diaries/" + diaryId + "/like"), parentToken, null);

        // 关掉「家长·点赞」
        callAuth(put("/api/families/" + familyId + "/role-permissions"), ownerToken,
                "{\"permissions\":[{"
                        + "\"roleCode\":\"parent\",\"permCode\":\"diary.like\",\"allow\":false}]}");

        // 再点赞 → 403/3007
        String blocked = callExpect(post("/api/families/" + familyId + "/diaries/" + diaryId + "/like"),
                403, parentToken, null);
        assertThat(JsonPath.<Number>read(blocked, "$.code").intValue()).isEqualTo(3007);

        // 详情里的 canLike 也要跟着变，否则前端会画一颗亮着的红心
        assertThat(JsonPath.<Boolean>read(
                callAuth(get("/api/families/" + familyId + "/diaries/" + diaryId), parentToken, null),
                "$.data.canLike")).isFalse();

        // 取消点赞不受约束：开关一关，已经点过的人还必须撤得掉
        String unliked = callAuth(delete("/api/families/" + familyId + "/diaries/" + diaryId + "/like"),
                parentToken, null);
        assertThat(JsonPath.<Number>read(unliked, "$.data.likeCount").intValue()).isZero();

        // 创建者不受约束
        callAuth(post("/api/families/" + familyId + "/diaries/" + diaryId + "/like"), ownerToken, null);
        assertThat(JsonPath.<Number>read(
                callAuth(get("/api/families/" + familyId + "/diaries/" + diaryId), ownerToken, null),
                "$.data.likeCount").intValue()).isEqualTo(1);
    }

    @Test
    @DisplayName("点赞人与评论者的角色：创建者看得到，其他成员看到 null")
    void roleTierHiddenFromNonOwner() throws Exception {
        String ownerToken = login("mock:openid-role-owner", "13172000031");
        long familyId = createFamily(ownerToken, "角色可见性家");
        long childId = addChild(familyId, ownerToken, "果果");
        long diaryId = postDiaryId(familyId, ownerToken, childId, "第一条", null);
        String base = "/api/families/" + familyId + "/diaries/" + diaryId;

        String parentToken = login("mock:openid-role-parent", "13172000032");
        joinAsParent(familyId, userIdOf(parentToken));
        // 两边都点、都评：这样每个视角里都同时有"我的行"和"别人的行"
        callAuth(post(base + "/like"), ownerToken, null);
        callAuth(post(base + "/like"), parentToken, null);
        callAuth(post(base + "/comments"), ownerToken,
                "{\"contentType\":\"text\",\"content\":\"创建者说一句\"}");
        callAuth(post(base + "/comments"), parentToken,
                "{\"contentType\":\"text\",\"content\":\"我来说一句\"}");

        // 创建者视角：看得到对方的角色档位
        assertThat(JsonPath.<List<Map<String, Object>>>read(
                callAuth(get(base + "/likes"), ownerToken, null), "$.data"))
                .allMatch(m -> m.get("role") != null);
        assertThat(JsonPath.<List<Map<String, Object>>>read(
                callAuth(get(base + "/comments"), ownerToken, null), "$.data"))
                .allMatch(m -> m.get("authorRole") != null);

        // 普通成员视角：整列都没有角色（前端据此不画"家长/亲友/小孩"标签）。
        // 自己那一行同样为 null —— 列表不是"我的资料"，规则统一才不会一个列表改对、另一个改歪。
        assertThat(JsonPath.<List<Map<String, Object>>>read(
                callAuth(get(base + "/likes"), parentToken, null), "$.data"))
                .allMatch(m -> m.get("role") == null);
        assertThat(JsonPath.<List<Map<String, Object>>>read(
                callAuth(get(base + "/comments"), parentToken, null), "$.data"))
                .allMatch(m -> m.get("authorRole") == null);
    }

    @Test
    @DisplayName("看不见的日记不能互动：别人家的 / 已删除的都返回 404")
    void cannotInteractWithInvisibleDiary() throws Exception {
        String token = login("mock:openid-like-invisible", "13172000009");
        long familyId = createFamily(token, "我的家");
        long childId = addChild(familyId, token, "果果");
        long diaryId = postDiaryId(familyId, token, childId, "第一条", null);

        String outsider = login("mock:openid-like-outsider", "13172000010");
        long otherFamily = createFamily(outsider, "别人家");

        // 用别人的家庭 id + 我的日记 id：**家庭鉴权先拦**（4004），到不了日记可见性那一步。
        // 这不是缺陷——外层先拒绝意味着连"这个家庭里有没有这条日记"都不会泄漏
        String wrongFamily = callExpect(post("/api/families/" + otherFamily + "/diaries/"
                + diaryId + "/like"), 404, token, null);
        assertThat(JsonPath.<Integer>read(wrongFamily, "$.code")).isEqualTo(4004);

        // 删掉日记（进回收站）之后，点赞与评论都必须 404
        callAuth(delete("/api/families/" + familyId + "/diaries/" + diaryId), token, null);
        String onDeleted = callExpect(post("/api/families/" + familyId + "/diaries/"
                + diaryId + "/like"), 404, token, null);
        assertThat(JsonPath.<Integer>read(onDeleted, "$.code")).isEqualTo(4006);
        String commentOnDeleted = callExpect(post("/api/families/" + familyId + "/diaries/"
                + diaryId + "/comments"), 404, token,
                "{\"contentType\":\"text\",\"content\":\"还能评论吗\"}");
        assertThat(JsonPath.<Integer>read(commentOnDeleted, "$.code")).isEqualTo(4006);
    }

    @Test
    @DisplayName("删日记再恢复：点赞与评论数原样回来，不因删除而清零")
    void countsSurviveDeleteAndRestore() throws Exception {
        String token = login("mock:openid-like-restore", "13172000011");
        long familyId = createFamily(token, "恢复计数的家");
        long childId = addChild(familyId, token, "果果");
        long diaryId = postDiaryId(familyId, token, childId, "第一条", null);
        String base = "/api/families/" + familyId + "/diaries/" + diaryId;

        callAuth(post(base + "/like"), token, null);
        callAuth(post(base + "/comments"), token,
                "{\"contentType\":\"text\",\"content\":\"好可爱\"}");

        callAuth(delete(base), token, null);
        // 删除只改日记自身状态，不碰计数：03 §3「点赞记录与 like_count 都不动，恢复后自动还原」
        Map<String, Object> afterDelete = jdbc.queryForMap(
                "SELECT like_count, comment_count FROM diary WHERE id = ?", diaryId);
        assertThat(((Number) afterDelete.get("like_count")).intValue()).isEqualTo(1);
        assertThat(((Number) afterDelete.get("comment_count")).intValue()).isEqualTo(1);

        callAuth(post(base + "/restore"), token, null);
        String detail = callAuth(get(base), token, null);
        assertThat(JsonPath.<Number>read(detail, "$.data.likeCount").intValue()).isEqualTo(1);
        assertThat(JsonPath.<Number>read(detail, "$.data.commentCount").intValue()).isEqualTo(1);
        assertThat(JsonPath.<Boolean>read(detail, "$.data.likedByMe")).isTrue();
    }

    // ------------------------------------------------------------------ 评论

    @Test
    @DisplayName("发评论：列表按时间升序，计数与 canDelete 都由服务端给")
    void postAndListComments() throws Exception {
        String token = login("mock:openid-cmt-basic", "13172000012");
        long familyId = createFamily(token, "评论的家");
        long childId = addChild(familyId, token, "果果");
        long diaryId = postDiaryId(familyId, token, childId, "第一条", null);
        String base = "/api/families/" + familyId + "/diaries/" + diaryId;

        String created = callAuth(post(base + "/comments"), token,
                "{\"contentType\":\"text\",\"content\":\"今天会走路了\"}");
        // 文本评论落库即待审：作者自己看得到，但**计数不含待审**——
        // 别人看到"2 条评论"却只读得到 1 条，数量本身就是泄漏。
        // 这里不断言返回时的计数：审核可能已经跑完（0 或 1 都对），
        // 计数规则由 AuditQuotaE2ETest 用"永远待审"的场景确定性地钉住
        assertThat(JsonPath.<String>read(created, "$.data.comment.auditStatus")).isIn("auditing", "normal");
        assertThat(JsonPath.<String>read(created, "$.data.comment.content")).isEqualTo("今天会走路了");
        assertThat(JsonPath.<Boolean>read(created, "$.data.comment.mine")).isTrue();
        assertThat(JsonPath.<Boolean>read(created, "$.data.comment.canDelete")).isTrue();

        // 等后台把这条审成通过，后面的计数才是确定的
        long firstCommentId = JsonPath.<Number>read(created, "$.data.comment.id").longValue();
        awaitCommentAudit(firstCommentId, "normal", 5000);

        callAuth(post(base + "/comments"), token, "{\"contentType\":\"emoji\",\"content\":\"[smile]\"}");
        List<Map<String, Object>> list = JsonPath.read(
                callAuth(get(base + "/comments"), token, null), "$.data");
        assertThat(list).hasSize(2);
        assertThat(list.get(0).get("content")).isEqualTo("今天会走路了");
        assertThat(list.get(1).get("content")).isEqualTo("[smile]");
        assertThat(list.get(1).get("contentType")).isEqualTo("emoji");

        String detail = callAuth(get(base), token, null);
        assertThat(JsonPath.<Number>read(detail, "$.data.commentCount").intValue()).isEqualTo(2);
    }

    @Test
    @DisplayName("评论内容校验：空 / 超长 / 表情格式错都是 400/1024")
    void commentValidation() throws Exception {
        String token = login("mock:openid-cmt-valid", "13172000013");
        long familyId = createFamily(token, "校验的家");
        long childId = addChild(familyId, token, "果果");
        long diaryId = postDiaryId(familyId, token, childId, "第一条", null);
        String url = "/api/families/" + familyId + "/diaries/" + diaryId + "/comments";

        assertThat(JsonPath.<Integer>read(callExpect(post(url), 400, token,
                "{\"contentType\":\"text\",\"content\":\"   \"}"), "$.code")).isEqualTo(1024);

        String longText = "字".repeat(201);
        assertThat(JsonPath.<Integer>read(callExpect(post(url), 400, token,
                "{\"contentType\":\"text\",\"content\":\"" + longText + "\"}"), "$.code"))
                .isEqualTo(1024);

        // 表情必须是 [a-z...] 编码；裸文字冒充 emoji 会被格式挡掉，
        // 否则一条自由文本就能绕过"表情不送审"这条捷径
        assertThat(JsonPath.<Integer>read(callExpect(post(url), 400, token,
                "{\"contentType\":\"emoji\",\"content\":\"这不是表情\"}"), "$.code"))
                .isEqualTo(1024);
        assertThat(JsonPath.<Integer>read(callExpect(post(url), 400, token,
                "{\"contentType\":\"video\",\"content\":\"x\"}"), "$.code")).isEqualTo(1024);
    }

    @Test
    @DisplayName("评论受 diary.comment 开关约束：小孩被关掉就发不了（点赞不受影响）")
    void commentIsGatedBySwitch() throws Exception {
        String ownerToken = login("mock:openid-cmt-switch", "13172000014");
        long familyId = createFamily(ownerToken, "评论开关的家");
        long childId = addChild(familyId, ownerToken, "果果");
        long diaryId = postDiaryId(familyId, ownerToken, childId, "第一条", null);
        String base = "/api/families/" + familyId + "/diaries/" + diaryId;

        String kidToken = login("mock:openid-cmt-switch-kid", "13172000015");
        long kidUserId = userIdOf(kidToken);
        jdbc.update("INSERT INTO family_member(family_id, user_id, role, status, joined_at, deleted_seq) "
                + "VALUES (?, ?, 'kid', 'active', ?, 0)", familyId, kidUserId, System.currentTimeMillis());

        callAuth(put("/api/families/" + familyId + "/role-permissions"), ownerToken,
                "{\"permissions\":[{\"roleCode\":\"kid\",\"permCode\":\"diary.comment\",\"allow\":false}]}");

        String rejected = callExpect(post(base + "/comments"), 403, kidToken,
                "{\"contentType\":\"text\",\"content\":\"我也想说\"}");
        assertThat(JsonPath.<Integer>read(rejected, "$.code")).isEqualTo(3007);

        // 详情里 canComment 提前为 false，前端不该把这个按钮画出来
        String detail = callAuth(get(base), kidToken, null);
        assertThat(JsonPath.<Boolean>read(detail, "$.data.canComment")).isFalse();
        assertThat(JsonPath.<Boolean>read(detail, "$.data.canLike")).isTrue();

        // 家长仍可以评论
        callAuth(post(base + "/comments"), ownerToken,
                "{\"contentType\":\"text\",\"content\":\"我说可以\"}");
    }

    @Test
    @DisplayName("引用是快照：被引评论删掉后，引用处仍显示原话")
    void quoteSnapshotSurvivesDelete() throws Exception {
        String token = login("mock:openid-cmt-quote", "13172000016");
        long familyId = createFamily(token, "引用的家");
        long childId = addChild(familyId, token, "果果");
        long diaryId = postDiaryId(familyId, token, childId, "第一条", null);
        String base = "/api/families/" + familyId + "/diaries/" + diaryId;

        String first = callAuth(post(base + "/comments"), token,
                "{\"contentType\":\"text\",\"content\":\"今天会走路了\"}");
        long quotedId = JsonPath.<Number>read(first, "$.data.comment.id").longValue();

        String reply = callAuth(post(base + "/comments"), token,
                "{\"contentType\":\"text\",\"content\":\"真的吗\",\"quoteCommentId\":" + quotedId + "}");
        assertThat(JsonPath.<Number>read(reply, "$.data.comment.quoteCommentId").longValue())
                .isEqualTo(quotedId);
        assertThat(JsonPath.<String>read(reply, "$.data.comment.quoteContent")).isEqualTo("今天会走路了");

        // 删掉被引的那条
        callAuth(delete(base + "/comments/" + quotedId), token, null);

        List<Map<String, Object>> list = JsonPath.read(
                callAuth(get(base + "/comments"), token, null), "$.data");
        assertThat(list).hasSize(1);
        // 回查联表的话这里只能是 null 或"该评论已删除"，用户看不懂在回复什么
        assertThat(list.get(0).get("quoteContent")).isEqualTo("今天会走路了");
        assertThat(((Number) list.get(0).get("quoteCommentId")).longValue()).isEqualTo(quotedId);
    }

    @Test
    @DisplayName("评论显示家庭称谓：没昵称时有称谓就不是「家人」")
    void commentAuthorRelation() throws Exception {
        String token = login("mock:openid-cmt-relation", "13172000022");
        long familyId = createFamily(token, "称谓的家");
        long childId = addChild(familyId, token, "果果");
        long diaryId = postDiaryId(familyId, token, childId, "第一条", null);
        String childBase = "/api/families/" + familyId + "/children/" + childId;
        long memberId = jdbc.queryForObject(
                "SELECT owner_member_id FROM family WHERE id = ?", Long.class, familyId);
        callAuth(put(childBase + "/relations/" + memberId), token, "{\"relation\":\"妈妈\"}");

        String base = "/api/families/" + familyId + "/diaries/" + diaryId;
        String created = callAuth(post(base + "/comments"), token,
                "{\"contentType\":\"emoji\",\"content\":\"[smile]\"}");
        // 建号时昵称是空串：只回 authorName 的话前端只能画"家人"，
        // 评论区一屏全是"家人"，分不清谁说的
        assertThat(JsonPath.<String>read(created, "$.data.comment.authorName")).isEmpty();
        assertThat(JsonPath.<String>read(created, "$.data.comment.authorRelation")).isEqualTo("妈妈");

        long commentId = JsonPath.<Number>read(created, "$.data.comment.id").longValue();
        String reply = callAuth(post(base + "/comments"), token,
                "{\"contentType\":\"emoji\",\"content\":\"[smile]\",\"quoteCommentId\":" + commentId + "}");
        // 引用快照存的是"人话"：快照存空串会在回复条上留下"回复 ：…"
        assertThat(JsonPath.<String>read(reply, "$.data.comment.quoteAuthorName")).isEqualTo("妈妈");

        List<Map<String, Object>> list = JsonPath.read(
                callAuth(get(base + "/comments"), token, null), "$.data");
        assertThat(list.get(0).get("authorRelation")).isEqualTo("妈妈");
    }

    @Test
    @DisplayName("引用已删/不存在的评论：400/1025，不静默丢弃引用")
    void quoteMissingIsRejected() throws Exception {
        String token = login("mock:openid-cmt-quote-miss", "13172000017");
        long familyId = createFamily(token, "空引用的家");
        long childId = addChild(familyId, token, "果果");
        long diaryId = postDiaryId(familyId, token, childId, "第一条", null);
        String url = "/api/families/" + familyId + "/diaries/" + diaryId + "/comments";

        String missing = callExpect(post(url), 400, token,
                "{\"contentType\":\"text\",\"content\":\"回复\",\"quoteCommentId\":999999}");
        assertThat(JsonPath.<Integer>read(missing, "$.code")).isEqualTo(1025);

        // 已删的也不行
        String first = callAuth(post(url), token,
                "{\"contentType\":\"text\",\"content\":\"先发一条\"}");
        long commentId = JsonPath.<Number>read(first, "$.data.comment.id").longValue();
        callAuth(delete(url + "/" + commentId), token, null);

        String deletedQuote = callExpect(post(url), 400, token,
                "{\"contentType\":\"text\",\"content\":\"回复\",\"quoteCommentId\":" + commentId + "}");
        assertThat(JsonPath.<Integer>read(deletedQuote, "$.code")).isEqualTo(1025);
    }

    @Test
    @DisplayName("删评论权限：创建者能删任何人的，非创建者只能删自己的")
    void deleteCommentPermissions() throws Exception {
        String ownerToken = login("mock:openid-cmt-del-owner", "13172000018");
        long familyId = createFamily(ownerToken, "删评论的家");
        long childId = addChild(familyId, ownerToken, "果果");
        long diaryId = postDiaryId(familyId, ownerToken, childId, "第一条", null);
        String base = "/api/families/" + familyId + "/diaries/" + diaryId + "/comments";

        String parentToken = login("mock:openid-cmt-del-parent", "13172000019");
        joinAsParent(familyId, userIdOf(parentToken));

        String byParent = callAuth(post(base), parentToken,
                "{\"contentType\":\"text\",\"content\":\"妈妈写的\"}");
        long parentCommentId = JsonPath.<Number>read(byParent, "$.data.comment.id").longValue();

        String byOwner = callAuth(post(base), ownerToken,
                "{\"contentType\":\"text\",\"content\":\"爸爸写的\"}");
        long ownerCommentId = JsonPath.<Number>read(byOwner, "$.data.comment.id").longValue();

        // 家长删创建者的评论 → 403/3007（删别人的话是管理行为，只有创建者有）
        String denied = callExpect(delete(base + "/" + ownerCommentId), 403, parentToken, null);
        assertThat(JsonPath.<Integer>read(denied, "$.code")).isEqualTo(3007);

        // 创建者删家长的评论 → 允许
        String removed = callAuth(delete(base + "/" + parentCommentId), ownerToken, null);
        assertThat(JsonPath.<Number>read(removed, "$.data.commentCount").intValue()).isEqualTo(1);

        // 删自己的 → 允许
        String selfRemoved = callAuth(delete(base + "/" + ownerCommentId), ownerToken, null);
        assertThat(JsonPath.<Number>read(selfRemoved, "$.data.commentCount").intValue()).isZero();

        // 重复删 → 404/4009，不做"删了也 200"的伪幂等
        String twice = callExpect(delete(base + "/" + ownerCommentId), 404, ownerToken, null);
        assertThat(JsonPath.<Integer>read(twice, "$.code")).isEqualTo(4009);
    }

    @Test
    @DisplayName("comment.delete.own 关闭后，家长连自己的评论都删不掉（创建者不受影响）")
    void deleteOwnCommentFollowsSwitch() throws Exception {
        String ownerToken = login("mock:openid-cmt-own-owner", "13172000020");
        long familyId = createFamily(ownerToken, "关闭自删的家");
        long childId = addChild(familyId, ownerToken, "果果");
        long diaryId = postDiaryId(familyId, ownerToken, childId, "第一条", null);
        String base = "/api/families/" + familyId + "/diaries/" + diaryId + "/comments";

        String parentToken = login("mock:openid-cmt-own-parent", "13172000021");
        joinAsParent(familyId, userIdOf(parentToken));

        callAuth(put("/api/families/" + familyId + "/role-permissions"), ownerToken,
                "{\"permissions\":[{\"roleCode\":\"parent\",\"permCode\":\"comment.delete.own\",\"allow\":false}]}");

        String created = callAuth(post(base), parentToken,
                "{\"contentType\":\"text\",\"content\":\"我写的\"}");
        long commentId = JsonPath.<Number>read(created, "$.data.comment.id").longValue();
        // 发的时候 canDelete 就该是 false，前端不该画那个按钮
        assertThat(JsonPath.<Boolean>read(created, "$.data.comment.canDelete")).isFalse();

        String denied = callExpect(delete(base + "/" + commentId), 403, parentToken, null);
        assertThat(JsonPath.<Integer>read(denied, "$.code")).isEqualTo(3007);
    }
}
