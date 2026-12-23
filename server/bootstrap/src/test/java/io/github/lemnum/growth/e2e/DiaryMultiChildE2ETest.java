package io.github.lemnum.growth.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.github.lemnum.growth.application.family.ChildPurger;
import com.jayway.jsonpath.JsonPath;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockMultipartFile;

/**
 * 一条日记关联多个宝宝（V26）：发布 / 时间轴 / 相册 / 日历 / 搜索 / 详情 / 编辑 / 删宝宝改派。
 *
 * <p>手机号独占 {@code 1319400xxx} 段（见 {@code E2eSupport} 分配表）。
 */
class DiaryMultiChildE2ETest extends E2eSupport {

    @Autowired
    private ChildPurger childPurger;

    private void makeDue(long childId) {
        jdbc.update("UPDATE child SET purge_at = ? WHERE id = ?",
                System.currentTimeMillis() - 1000, childId);
    }

    private long postToChildren(long familyId, String token, List<Long> childIds,
                                String title, String requestId, List<Long> fileIds) throws Exception {
        StringBuilder body = new StringBuilder("{\"childIds\":[");
        for (int i = 0; i < childIds.size(); i++) {
            if (i > 0) {
                body.append(',');
            }
            body.append(childIds.get(i));
        }
        body.append("],\"title\":\"").append(title).append("\",\"content\":\"正文\"");
        if (fileIds != null && !fileIds.isEmpty()) {
            body.append(",\"fileIds\":[");
            for (int i = 0; i < fileIds.size(); i++) {
                if (i > 0) {
                    body.append(',');
                }
                body.append(fileIds.get(i));
            }
            body.append(']');
        }
        if (requestId != null) {
            body.append(",\"requestId\":\"").append(requestId).append('"');
        }
        body.append('}');
        String result = callAuth(post("/api/families/" + familyId + "/diaries"), token, body.toString());
        long diaryId = JsonPath.<Number>read(result, "$.data.diaryId").longValue();
        awaitAuditLandedIfPassMode(diaryId);
        return diaryId;
    }

    private List<String> timelineTitles(long familyId, String token, long childId) throws Exception {
        return JsonPath.read(callAuth(get("/api/families/" + familyId + "/diaries?childId="
                + childId + "&limit=50"), token, null), "$.data[*].title");
    }

    private long uploadImage(long familyId, String token) throws Exception {
        BufferedImage image = new BufferedImage(4, 3, BufferedImage.TYPE_INT_RGB);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(image, "png", out);
        MockMultipartFile part = new MockMultipartFile("file", "dc.png", "image/png", out.toByteArray());
        String body = mvc.perform(multipart("/api/families/" + familyId + "/files/images").file(part)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        return JsonPath.<Number>read(body, "$.data.fileId").longValue();
    }

    @Test
    @DisplayName("关联两个宝宝发布：两个宝宝时间轴/日历/搜索/相册各出现一次，全家相册只有一份")
    void postToTwoChildrenAppearsEverywhereOnce() throws Exception {
        String token = login("dc-owner-1", "13194000001");
        long familyId = createFamily(token, "多宝宝家");
        long a = addChild(familyId, token, "老大");
        long b = addChild(familyId, token, "老二");
        long fileId = uploadImage(familyId, token);

        // 主归属取 childIds[0]：按入口宝宝在前、未勾选入口宝宝时默认宝宝在前，服务端不按家庭顺序重排
        long diaryId = postToChildren(familyId, token, List.of(b, a), "一起玩",
                "dc-request-0001", List.of(fileId));

        assertThat(timelineTitles(familyId, token, a)).containsExactly("一起玩");
        assertThat(timelineTitles(familyId, token, b)).containsExactly("一起玩");

        // 日历与搜索也按关联表过滤
        for (long childId : List.of(a, b)) {
            String calendar = callAuth(get("/api/families/" + familyId + "/diaries/calendar?childId="
                    + childId), token, null);
            assertThat(JsonPath.<List<Integer>>read(calendar, "$.data[*].count"))
                    .as("宝宝 %s 的日历条数", childId).containsExactly(1);
            String search = callAuth(get("/api/families/" + familyId + "/diaries/search")
                    .param("childId", String.valueOf(childId)).param("q", "一起"), token, null);
            assertThat(JsonPath.<List<String>>read(search, "$.data[*].title")).containsExactly("一起玩");
        }

        // 按宝宝相册各自能看到；全家相册（不传 childId）只出现一份，不能因两个关联变两张
        for (long childId : List.of(a, b)) {
            String album = callAuth(get("/api/families/" + familyId + "/diaries/album?childId="
                    + childId), token, null);
            assertThat(JsonPath.<List<Number>>read(album, "$.data.images[*].diaryId"))
                    .as("宝宝 %s 的相册", childId)
                    .extracting(Number::longValue).containsExactly(diaryId);
        }
        String familyAlbum = callAuth(get("/api/families/" + familyId + "/diaries/album"), token, null);
        assertThat(JsonPath.<List<Number>>read(familyAlbum, "$.data.images[*].diaryId"))
                .extracting(Number::longValue).containsExactly(diaryId);

        // 卡片带关联宝宝名（主归属在前，其余按家庭顺序）
        String timeline = callAuth(get("/api/families/" + familyId + "/diaries?childId=" + a), token, null);
        assertThat(JsonPath.<String>read(timeline, "$.data[0].childNames")).isEqualTo("老二、老大");

        // 详情：children 按主归属优先 + 家庭顺序；主归属是传入的第一个（老二）
        String detail = callAuth(get("/api/families/" + familyId + "/diaries/" + diaryId), token, null);
        assertThat(JsonPath.<Number>read(detail, "$.data.childId").longValue()).isEqualTo(b);
        List<Map<String, Object>> children = JsonPath.read(detail, "$.data.children");
        assertThat(children).hasSize(2);
        assertThat(((Number) children.get(0).get("id")).longValue()).isEqualTo(b);
        assertThat(children.get(0).get("primary")).isEqualTo(true);
        assertThat(((Number) children.get(1).get("id")).longValue()).isEqualTo(a);
        assertThat(children.get(1).get("primary")).isEqualTo(false);

        // 老客户端只传 childId 仍然工作（走单元素归一化）
        String legacy = callAuth(post("/api/families/" + familyId + "/diaries"), token,
                "{\"childId\":" + b + ",\"title\":\"只写给老二\"}");
        long legacyId = JsonPath.<Number>read(legacy, "$.data.diaryId").longValue();
        awaitAuditLandedIfPassMode(legacyId);
        assertThat(timelineTitles(familyId, token, a)).contains("一起玩").doesNotContain("只写给老二");
        assertThat(timelineTitles(familyId, token, b)).contains("一起玩", "只写给老二");
    }

    @Test
    @DisplayName("校验：空 childIds / 别人的宝宝 / 不存在宝宝；重复 id 自动去重")
    void validationAndDeduplication() throws Exception {
        String owner = login("dc-owner-2", "13194000002");
        long familyId = createFamily(owner, "校验家");
        long a = addChild(familyId, owner, "老大");
        long b = addChild(familyId, owner, "老二");

        String empty = callExpect(post("/api/families/" + familyId + "/diaries"), 400, owner,
                "{\"childIds\":[],\"title\":\"空的\"}");
        assertThat(JsonPath.<Number>read(empty, "$.code").intValue()).isEqualTo(1000);
        String missing = callExpect(post("/api/families/" + familyId + "/diaries"), 400, owner,
                "{\"title\":\"没传宝宝\"}");
        assertThat(JsonPath.<Number>read(missing, "$.code").intValue()).isEqualTo(1000);

        String other = login("dc-other-2", "13194000003");
        long otherFamily = createFamily(other, "别人家");
        long otherChild = addChild(otherFamily, other, "别人家孩子");
        String crossed = callExpect(post("/api/families/" + familyId + "/diaries"), 404, owner,
                "{\"childIds\":[" + a + "," + otherChild + "],\"title\":\"越权\"}");
        assertThat(JsonPath.<Number>read(crossed, "$.code").intValue()).isEqualTo(4005);

        long diaryId = postToChildren(familyId, owner, List.of(a, a, b), "去重后", "dc-request-0002", null);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM diary_child WHERE diary_id = ? "
                + "AND deleted_seq = 0", Integer.class, diaryId)).isEqualTo(2);
        String detail = callAuth(get("/api/families/" + familyId + "/diaries/" + diaryId), owner, null);
        assertThat(JsonPath.<List<Map<String, Object>>>read(detail, "$.data.children")).hasSize(2);
    }

    @Test
    @DisplayName("详情与卡片称谓按查看宝宝算：从老二首页进入显示对老二的称谓与生日")
    void detailAndCardUseViewedChildRelation() throws Exception {
        String owner = login("dc-owner-3", "13194000004");
        long familyId = createFamily(owner, "称谓家");
        long a = addChild(familyId, owner, "老大");
        long b = addChild(familyId, owner, "老二");
        callAuth(put("/api/families/" + familyId + "/children/" + b), owner,
                "{\"name\":\"老二\",\"gender\":\"female\",\"birthday\":\"2024-02-02\"}");
        long memberId = jdbc.queryForObject("SELECT owner_member_id FROM family WHERE id = ?",
                Long.class, familyId);
        callAuth(put("/api/families/" + familyId + "/children/" + a + "/relations/" + memberId),
                owner, "{\"relation\":\"妈妈\"}");
        callAuth(put("/api/families/" + familyId + "/children/" + b + "/relations/" + memberId),
                owner, "{\"relation\":\"外婆\"}");

        long diaryId = postToChildren(familyId, owner, List.of(a, b), "共享记录", "dc-request-0003", null);

        String fromB = callAuth(get("/api/families/" + familyId + "/diaries/" + diaryId
                + "?childId=" + b), owner, null);
        assertThat(JsonPath.<Number>read(fromB, "$.data.childId").longValue()).isEqualTo(b);
        assertThat(JsonPath.<String>read(fromB, "$.data.childName")).isEqualTo("老二");
        assertThat(JsonPath.<String>read(fromB, "$.data.childBirthday")).isEqualTo("2024-02-02");
        assertThat(JsonPath.<String>read(fromB, "$.data.authorRelation")).isEqualTo("外婆");

        // 不传 childId（或传了未关联的宝宝）回落主归属老大
        String fromPrimary = callAuth(get("/api/families/" + familyId + "/diaries/" + diaryId), owner, null);
        assertThat(JsonPath.<Number>read(fromPrimary, "$.data.childId").longValue()).isEqualTo(a);
        assertThat(JsonPath.<String>read(fromPrimary, "$.data.authorRelation")).isEqualTo("妈妈");
        assertThat(JsonPath.<String>read(fromPrimary, "$.data.childBirthday")).isEqualTo("2025-06-01");

        // 卡片上的 myRelation 按当前时间轴宝宝算，而不是永远按主归属
        String timelineB = callAuth(get("/api/families/" + familyId + "/diaries?childId=" + b), owner, null);
        assertThat(JsonPath.<String>read(timelineB, "$.data[0].myRelation")).isEqualTo("外婆");
        String timelineA = callAuth(get("/api/families/" + familyId + "/diaries?childId=" + a), owner, null);
        assertThat(JsonPath.<String>read(timelineA, "$.data[0].myRelation")).isEqualTo("妈妈");
    }

    @Test
    @DisplayName("编辑整包替换关联：移除老大、加入老三后两侧时间轴立刻变化，且不重新送审")
    void updateReplacesChildren() throws Exception {
        String owner = login("dc-owner-4", "13194000005");
        long familyId = createFamily(owner, "改关联家");
        long a = addChild(familyId, owner, "老大");
        long b = addChild(familyId, owner, "老二");
        long c = addChild(familyId, owner, "老三");
        long diaryId = postToChildren(familyId, owner, List.of(a, b), "换关联", "dc-request-0004", null);
        assertThat(jdbc.queryForObject("SELECT edit_count FROM diary WHERE id = ?", Integer.class, diaryId))
                .isZero();

        String updated = callAuth(put("/api/families/" + familyId + "/diaries/" + diaryId), owner,
                "{\"title\":\"换关联\",\"content\":\"正文\",\"childIds\":[" + b + "," + c + "]}");
        assertThat(JsonPath.<Number>read(updated, "$.data.childId").longValue()).isEqualTo(b);
        List<Map<String, Object>> children = JsonPath.read(updated, "$.data.children");
        assertThat(children).extracting(m -> ((Number) m.get("id")).longValue())
                .containsExactly(b, c);
        assertThat(children.get(0).get("primary")).isEqualTo(true);

        assertThat(timelineTitles(familyId, owner, a)).doesNotContain("换关联");
        assertThat(timelineTitles(familyId, owner, b)).containsExactly("换关联");
        assertThat(timelineTitles(familyId, owner, c)).containsExactly("换关联");
        assertThat(jdbc.queryForObject("SELECT child_id FROM diary WHERE id = ?", Long.class, diaryId))
                .isEqualTo(b);
        assertThat(jdbc.queryForObject("SELECT audit_status FROM diary WHERE id = ?", String.class, diaryId))
                .isEqualTo("pass");

        // 不传 childIds 的编辑（老客户端）不动关联
        String contentOnly = callAuth(put("/api/families/" + familyId + "/diaries/" + diaryId), owner,
                "{\"title\":\"只改标题\",\"content\":\"正文\"}");
        assertThat(JsonPath.<List<Map<String, Object>>>read(contentOnly, "$.data.children"))
                .extracting(m -> ((Number) m.get("id")).longValue())
                .containsExactly(b, c);

        // 传空数组是非法：至少保留一个宝宝
        String empty = callExpect(put("/api/families/" + familyId + "/diaries/" + diaryId), 400, owner,
                "{\"title\":\"只改标题\",\"content\":\"正文\",\"childIds\":[]}");
        assertThat(JsonPath.<Number>read(empty, "$.code").intValue()).isEqualTo(1000);
    }

    @Test
    @DisplayName("删宝宝：共享日记不阻止，到期清理把主关联改派给剩余宝宝；唯一归属仍阻止")
    void deleteChildReassignsPrimary() throws Exception {
        String owner = login("dc-owner-5", "13194000006");
        long familyId = createFamily(owner, "删宝宝家");
        long a = addChild(familyId, owner, "老大");
        long b = addChild(familyId, owner, "老二");
        long c = addChild(familyId, owner, "老三");
        long sharedId = postToChildren(familyId, owner, List.of(a, b), "共享日记",
                "dc-request-0005", null);
        long soleId = postToChildren(familyId, owner, List.of(c), "老三专属",
                "dc-request-0006", null);

        // 老三只有这一条活跃日记：阻止并给出条数
        String blocked = callExpect(delete("/api/families/" + familyId + "/children/" + c), 403, owner, null);
        assertThat(JsonPath.<Number>read(blocked, "$.code").intValue()).isEqualTo(3015);
        assertThat(JsonPath.<String>read(blocked, "$.message")).contains("1 条记录");

        // 老大只有共享日记：不阻止申请删除；冷静期内首页仍看得到（撤销后原样恢复）
        String pendingA = callAuth(delete("/api/families/" + familyId + "/children/" + a), owner, null);
        assertThat(JsonPath.<Boolean>read(pendingA, "$.data.pendingDelete")).isTrue();
        assertThat(timelineTitles(familyId, owner, a)).contains("共享日记");
        assertThat(timelineTitles(familyId, owner, b)).contains("共享日记");

        // 老大在待删除，老二是共享日记唯一剩余可用归属：此时删老二会把它变成无主日记，必须阻止
        String blockedB = callExpect(delete("/api/families/" + familyId + "/children/" + b), 403, owner, null);
        assertThat(JsonPath.<Number>read(blockedB, "$.code").intValue()).isEqualTo(3015);

        // 到期清理老大：解除老大的关联，主关联改派给老二，前端与缓存列同步
        makeDue(a);
        ChildPurger.Result result = childPurger.purge();
        assertThat(result.finished()).contains(a);
        assertThat(jdbc.queryForObject("SELECT child_id FROM diary WHERE id = ?", Long.class, sharedId))
                .as("主归属缓存列改派给仍存在的宝宝").isEqualTo(b);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM diary_child WHERE diary_id = ? "
                + "AND child_id = ? AND deleted_seq = 0", Integer.class, sharedId, a)).isZero();
        assertThat(jdbc.queryForObject("SELECT is_primary FROM diary_child WHERE diary_id = ? "
                + "AND child_id = ? AND deleted_seq = 0", Integer.class, sharedId, b)).isEqualTo(1);

        assertThat(timelineTitles(familyId, owner, b)).containsExactly("共享日记");
        String detail = callAuth(get("/api/families/" + familyId + "/diaries/" + sharedId), owner, null);
        assertThat(JsonPath.<Number>read(detail, "$.data.childId").longValue()).isEqualTo(b);
        List<Map<String, Object>> children = JsonPath.read(detail, "$.data.children");
        assertThat(children).hasSize(1);
        assertThat(((Number) children.get(0).get("id")).longValue()).isEqualTo(b);
        assertThat(children.get(0).get("primary")).isEqualTo(true);

        // 老三的专属日记没被波及
        assertThat(timelineTitles(familyId, owner, c)).containsExactly("老三专属");
        assertThat(jdbc.queryForObject("SELECT child_id FROM diary WHERE id = ?", Long.class, soleId))
                .isEqualTo(c);
    }
}
