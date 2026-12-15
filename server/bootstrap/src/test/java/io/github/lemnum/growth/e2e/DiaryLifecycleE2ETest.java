package io.github.lemnum.growth.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import com.jayway.jsonpath.JsonPath;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 日记的详情 / 编辑 / 删除。
 *
 * <p>这三条接口的权限不是同一套，测试必须分开验：
 * <ul>
 *   <li><b>详情</b>：只要看得见就能看（成员即可，frozen 家庭也能看）</li>
 *   <li><b>编辑</b>：<b>只有作者本人</b>。创建者能删别人的记录，但不能改别人的措辞</li>
 *   <li><b>删除</b>：作者本人走 {@code diary.delete.own} 开关，创建者直接过（07 §2.3）</li>
 * </ul>
 */
class DiaryLifecycleE2ETest extends E2eSupport {

    @Test
    @DisplayName("详情：字段齐全，canEdit/canDelete 按「我是谁」算")
    void detailReturnsPermissions() throws Exception {
        String ownerToken = login("mock:openid-detail-owner", "13710001111");
        long familyId = createFamily(ownerToken, "详情的家");
        long childId = addChild(familyId, ownerToken, "朵朵");
        long diaryId = postDiaryId(familyId, ownerToken, childId, "第一次自己拿勺子", null);

        String body = callAuth(get("/api/families/" + familyId + "/diaries/" + diaryId), ownerToken, null);
        assertThat(JsonPath.<String>read(body, "$.data.title")).isEqualTo("第一次自己拿勺子");
        assertThat(JsonPath.<String>read(body, "$.data.textContent")).isEqualTo("正文");
        assertThat(JsonPath.<String>read(body, "$.data.childName")).isEqualTo("朵朵");
        // 详情页要算"这条记录那天他多大"：年龄不落库，所以把生日一起下发
        assertThat(JsonPath.<String>read(body, "$.data.childBirthday")).isEqualTo("2025-06-01");
        assertThat(JsonPath.<String>read(body, "$.data.auditStatus")).isEqualTo("pass");
        assertThat(JsonPath.<Number>read(body, "$.data.editCount").intValue()).isZero();
        assertThat(JsonPath.<Boolean>read(body, "$.data.mine")).isTrue();
        assertThat(JsonPath.<Boolean>read(body, "$.data.canEdit")).isTrue();
        assertThat(JsonPath.<Boolean>read(body, "$.data.canDelete")).isTrue();
        assertThat(JsonPath.<Number>read(body, "$.data.postTime").longValue()).isPositive();

        // 以 parent 身份进来：看得到，但改不了也删不了（家长默认能删自己的，不能删别人的）
        String parentToken = login("mock:openid-detail-parent", "13710002222");
        joinAsParent(familyId, userIdOf(parentToken));
        String asParent = callAuth(get("/api/families/" + familyId + "/diaries/" + diaryId), parentToken, null);
        assertThat(JsonPath.<Boolean>read(asParent, "$.data.mine")).isFalse();
        assertThat(JsonPath.<Boolean>read(asParent, "$.data.canEdit")).isFalse();
        assertThat(JsonPath.<Boolean>read(asParent, "$.data.canDelete")).isFalse();

        // 非成员：4004 而不是 4006 —— 先过家庭那道门，连"这条日记存不存在"都不该知道
        String strangerToken = login("mock:openid-detail-stranger", "13710003333");
        String asStranger = callExpect(get("/api/families/" + familyId + "/diaries/" + diaryId),
                404, strangerToken, null);
        assertThat(JsonPath.<Integer>read(asStranger, "$.code")).isEqualTo(4004);

        // 同一个家庭里不存在的 diaryId 是 4006
        String missing = callExpect(get("/api/families/" + familyId + "/diaries/999999"),
                404, ownerToken, null);
        assertThat(JsonPath.<Integer>read(missing, "$.code")).isEqualTo(4006);
    }

    @Test
    @DisplayName("编辑：只有作者能改，改完重新审核并累加 editCount")
    void editOnlyByAuthorAndReaudits() throws Exception {
        String ownerToken = login("mock:openid-edit-owner", "13710004444");
        long familyId = createFamily(ownerToken, "编辑的家");
        long childId = addChild(familyId, ownerToken, "果果");

        String authorToken = login("mock:openid-edit-author", "13710005555");
        joinAsParent(familyId, userIdOf(authorToken));
        long diaryId = postDiaryId(familyId, authorToken, childId, "原标题", null);

        String updated = callAuth(put("/api/families/" + familyId + "/diaries/" + diaryId), authorToken,
                "{\"title\":\"改过的标题\",\"content\":\"改过的正文\"}");
        assertThat(JsonPath.<String>read(updated, "$.data.title")).isEqualTo("改过的标题");
        assertThat(JsonPath.<String>read(updated, "$.data.textContent")).isEqualTo("改过的正文");
        assertThat(JsonPath.<Number>read(updated, "$.data.editCount").intValue()).isEqualTo(1);
        // 审核是异步的：接口返回时结论可能还没出来。等它落地再看状态，
        // 否则后面几个"改不了"的用例会先撞上 5003（审核中）而不是它们要验证的错误码
        awaitDiaryAudit(diaryId, "pass", 5000);
        String afterAudit = callAuth(get("/api/families/" + familyId + "/diaries/" + diaryId),
                authorToken, null);
        assertThat(JsonPath.<String>read(afterAudit, "$.data.auditStatus")).isEqualTo("pass");

        // 时间轴看到的是新内容（不是缓存里的旧标题）
        String timeline = callAuth(get("/api/families/" + familyId + "/diaries?childId=" + childId),
                authorToken, null);
        assertThat(JsonPath.<List<String>>read(timeline, "$.data[*].title")).containsExactly("改过的标题");

        // 创建者也不能改别人的措辞：删是管理行为，改是改写事实
        String asOwner = callExpect(put("/api/families/" + familyId + "/diaries/" + diaryId),
                403, ownerToken, "{\"title\":\"我来改\",\"content\":\"x\"}");
        assertThat(JsonPath.<Integer>read(asOwner, "$.code")).isEqualTo(3007);

        // 正文长度上限与发布一致（复用同一套校验）
        String tooLong = callExpect(put("/api/families/" + familyId + "/diaries/" + diaryId),
                400, authorToken, "{\"title\":\"x\",\"content\":\"" + "字".repeat(2001) + "\"}");
        assertThat(JsonPath.<Integer>read(tooLong, "$.code")).isEqualTo(1010);

        // 标题正文都清空且没有图片 → 1008（与发布同一条规则）
        String empty = callExpect(put("/api/families/" + familyId + "/diaries/" + diaryId),
                400, authorToken, "{\"title\":\"  \",\"content\":null}");
        assertThat(JsonPath.<Integer>read(empty, "$.code")).isEqualTo(1008);
    }

    @Test
    @DisplayName("编辑可以改日子：不传则不动，改了就挪，未来时间被拒")
    void editCanMovePostTime() throws Exception {
        String token = login("mock:openid-edit-day", "13710001234");
        long familyId = createFamily(token, "改日子的家");
        long childId = addChild(familyId, token, "小满");

        // 补录两个月前的事：发布接口本来就允许 postTime 早于现在
        long backdated = System.currentTimeMillis() - 60L * 86400_000;
        String posted = callAuth(post("/api/families/" + familyId + "/diaries"), token,
                "{\"childId\":" + childId + ",\"title\":\"补录的事\",\"content\":\"正文\",\"postTime\":"
                        + backdated + "}");
        long diaryId = JsonPath.<Number>read(posted, "$.data.diaryId").longValue();
        awaitAuditLandedIfPassMode(diaryId);

        String detail = callAuth(get("/api/families/" + familyId + "/diaries/" + diaryId), token, null);
        long createdAt = JsonPath.<Number>read(detail, "$.data.createdAt").longValue();
        assertThat(JsonPath.<Number>read(detail, "$.data.postTime").longValue()).isEqualTo(backdated);
        // 两列没有混用：补录把「哪天的事」放回两个月前，落库时刻仍是现在
        assertThat(createdAt).isGreaterThan(backdated);

        // 不传 postTime：只改文字，日子一个毫秒都不动
        String kept = callAuth(put("/api/families/" + familyId + "/diaries/" + diaryId), token,
                "{\"title\":\"补录的事\",\"content\":\"改过正文\"}");
        assertThat(JsonPath.<Number>read(kept, "$.data.postTime").longValue()).isEqualTo(backdated);
        assertThat(JsonPath.<Number>read(kept, "$.data.createdAt").longValue()).isEqualTo(createdAt);
        awaitAuditLandedIfPassMode(diaryId);

        // 传了：挪到那一天，详情与时间轴同步（时间轴按 post_time 排序，所以这条会换位置）
        long movedTo = System.currentTimeMillis() - 3L * 86400_000;
        String moved = callAuth(put("/api/families/" + familyId + "/diaries/" + diaryId), token,
                "{\"title\":\"补录的事\",\"content\":\"改过正文\",\"postTime\":" + movedTo + "}");
        assertThat(JsonPath.<Number>read(moved, "$.data.postTime").longValue()).isEqualTo(movedTo);
        awaitAuditLandedIfPassMode(diaryId);
        String timeline = callAuth(get("/api/families/" + familyId + "/diaries?childId=" + childId),
                token, null);
        assertThat(JsonPath.<List<Number>>read(timeline, "$.data[*].postTime"))
                .containsExactly(movedTo);

        // 未来时间：与发布同一口径 1012 —— 时间轴顶部不能挂一条还没发生的事。
        // 带上 title 是必须的：先过 1008（全空）才轮到时间校验，否则测的是另一条规则
        String future = callExpect(put("/api/families/" + familyId + "/diaries/" + diaryId), 400, token,
                "{\"title\":\"补录的事\",\"content\":\"改过正文\",\"postTime\":"
                        + (System.currentTimeMillis() + 86400_000L) + "}");
        assertThat(JsonPath.<Integer>read(future, "$.code")).isEqualTo(1012);
        String afterReject = callAuth(get("/api/families/" + familyId + "/diaries/" + diaryId), token, null);
        assertThat(JsonPath.<Number>read(afterReject, "$.data.postTime").longValue()).isEqualTo(movedTo);
    }

    @Test
    @DisplayName("编辑也走幂等边界：审核中的记录拒绝编辑（409/5003）")
    void editingWhileAuditingConflicts() throws Exception {
        String token = login("mock:openid-edit-auditing", "13710006666");
        long familyId = createFamily(token, "审核中的家");
        long childId = addChild(familyId, token, "安安");
        long diaryId = postDiaryId(familyId, token, childId, "待审的", null);

        // 模拟"审核还没回来"：直接把状态按回 auditing（真实场景由编辑/发布后尚未回填造成）
        jdbc.update("UPDATE diary SET audit_status = 'auditing' WHERE id = ?", diaryId);

        String conflict = callExpect(put("/api/families/" + familyId + "/diaries/" + diaryId),
                409, token, "{\"title\":\"改一下\",\"content\":\"x\"}");
        assertThat(JsonPath.<Integer>read(conflict, "$.code")).isEqualTo(5003);

        // 审核中不给出编辑入口，但详情仍然能看（作者可见自己的待审内容）
        String detail = callAuth(get("/api/families/" + familyId + "/diaries/" + diaryId), token, null);
        assertThat(JsonPath.<String>read(detail, "$.data.auditStatus")).isEqualTo("auditing");
        assertThat(JsonPath.<Boolean>read(detail, "$.data.canEdit")).isFalse();
    }

    @Test
    @DisplayName("删除：从时间轴与详情同时消失，重复删返回 404")
    void deleteHidesEverywhere() throws Exception {
        String token = login("mock:openid-del-author", "13710007777");
        long familyId = createFamily(token, "删除的家");
        long childId = addChild(familyId, token, "豆豆");
        long diaryId = postDiaryId(familyId, token, childId, "要删的", null);
        postDiaryId(familyId, token, childId, "留下的", null);

        callAuth(delete("/api/families/" + familyId + "/diaries/" + diaryId), token, null);

        // 逻辑删除写的是自身 id，不是 1：唯一索引才能容纳同一业务键的多次删除
        Long deletedSeq = jdbc.queryForObject("SELECT deleted_seq FROM diary WHERE id = ?", Long.class, diaryId);
        assertThat(deletedSeq).isEqualTo(diaryId);
        assertThat(jdbc.queryForObject("SELECT deleted_by FROM diary WHERE id = ?", Long.class, diaryId))
                .as("记下是谁删的，回收站要用").isNotNull();

        String timeline = callAuth(get("/api/families/" + familyId + "/diaries?childId=" + childId), token, null);
        assertThat(JsonPath.<List<String>>read(timeline, "$.data[*].title")).containsExactly("留下的");

        String gone = callExpect(get("/api/families/" + familyId + "/diaries/" + diaryId), 404, token, null);
        assertThat(JsonPath.<Integer>read(gone, "$.code")).isEqualTo(4006);

        // 重复删：不做"删了也 200"的伪幂等，如实告诉调用方已经没了
        String again = callExpect(delete("/api/families/" + familyId + "/diaries/" + diaryId), 404, token, null);
        assertThat(JsonPath.<Integer>read(again, "$.code")).isEqualTo(4006);
    }

    @Test
    @DisplayName("删除权限：创建者能删别人的，家长不能删别人的")
    void deletePermissions() throws Exception {
        String ownerToken = login("mock:openid-del-owner", "13710008888");
        long familyId = createFamily(ownerToken, "权限的家");
        long childId = addChild(familyId, ownerToken, "大宝");

        String authorToken = login("mock:openid-del-parent1", "13710009999");
        joinAsParent(familyId, userIdOf(authorToken));
        long byParent = postDiaryId(familyId, authorToken, childId, "家长写的", null);

        String otherToken = login("mock:openid-del-parent2", "13710000001");
        joinAsParent(familyId, userIdOf(otherToken));

        // 另一个家长删不了（不是作者、不是创建者）
        String forbidden = callExpect(delete("/api/families/" + familyId + "/diaries/" + byParent),
                403, otherToken, null);
        assertThat(JsonPath.<Integer>read(forbidden, "$.code")).isEqualTo(3007);

        // 创建者能删（07 §2.3：isAdmin 只对"删内容"放开，低于创建者）
        callAuth(delete("/api/families/" + familyId + "/diaries/" + byParent), ownerToken, null);
        assertThat(jdbc.queryForObject("SELECT deleted_seq FROM diary WHERE id = ?", Long.class, byParent))
                .isEqualTo(byParent);
    }

    @Test
    @DisplayName("删除开关关掉后：自己的也删不了，canDelete 同步为 false")
    void deleteOwnDisabledBySwitch() throws Exception {
        String ownerToken = login("mock:openid-switch-owner", "13710000002");
        long familyId = createFamily(ownerToken, "开关的家");
        long childId = addChild(familyId, ownerToken, "二宝");

        String authorToken = login("mock:openid-switch-author", "13710000003");
        joinAsParent(familyId, userIdOf(authorToken));
        long diaryId = postDiaryId(familyId, authorToken, childId, "家长写的", null);

        // 创建者把「家长删自己日记」关掉
        jdbc.update("UPDATE family_role_permission SET allow = 0 "
                + "WHERE family_id = ? AND role_code = 'parent' AND perm_code = 'diary.delete.own'", familyId);

        String detail = callAuth(get("/api/families/" + familyId + "/diaries/" + diaryId), authorToken, null);
        assertThat(JsonPath.<Boolean>read(detail, "$.data.canDelete")).isFalse();
        assertThat(JsonPath.<Boolean>read(detail, "$.data.canEdit")).as("编辑不受这个开关管").isTrue();

        String forbidden = callExpect(delete("/api/families/" + familyId + "/diaries/" + diaryId),
                403, authorToken, null);
        assertThat(JsonPath.<Integer>read(forbidden, "$.code")).isEqualTo(3007);

        // 家庭进入冷静期（frozen）：读仍可以，写一律 3012
        jdbc.update("UPDATE family SET status = 'frozen' WHERE id = ?", familyId);
        String readonly = callAuth(get("/api/families/" + familyId + "/diaries/" + diaryId), authorToken, null);
        assertThat(JsonPath.<String>read(readonly, "$.data.title")).isEqualTo("家长写的");

        String frozen = callExpect(delete("/api/families/" + familyId + "/diaries/" + diaryId),
                403, authorToken, null);
        assertThat(JsonPath.<Integer>read(frozen, "$.code")).isEqualTo(3012);
    }
}
