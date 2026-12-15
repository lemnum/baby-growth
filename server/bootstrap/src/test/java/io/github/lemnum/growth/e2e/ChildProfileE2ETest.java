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
 * 宝宝档案：详情、编辑、删除、家人称谓（02 §S6 / §S8）。
 *
 * <p>按"每个决定都有一个必错的实现方式"组织：
 * <ol>
 *   <li><b>改名要立刻反映到所有读路径</b>：时间轴卡片与日记详情里的 {@code childName}
 *       都是 join 出来的，改名后不该还显示旧名——如果谁把名字冗余到了 {@code diary} 里，
 *       这条会红</li>
 *   <li><b>删除档案前必须先清空活跃日记</b>（403/3015）。反过来（静默级联）是一次点击
 *       删掉几十条内容，而且用户没有任何撤销入口</li>
 *   <li><b>删除先置待删除、7 天后才移出家庭</b>：期间只读、创建者可撤销；到期清理用 CAS，
 *       与撤销同一刻发生时以撤销为准</li>
 *   <li><b>到期清理要级联清绑定与称谓</b>：只删档案会让 {@code isChildBound} 永远为 true，
 *       那个 id 从此绑不上、也解不开</li>
 *   <li><b>称谓是 upsert 不是 append</b>：改两次只留一行，否则"妈妈"会变成两条、
 *       列表里出现两个"妈妈"</li>
 *   <li><b>称谓权限</b>：创建者改任何人、家长只改自己、小孩不能改</li>
 * </ol>
 *
 * <p>手机号独占 {@code 13190000xxx} 段（E2eSupport 里有分配表）。
 */
class ChildProfileE2ETest extends E2eSupport {

    @Autowired
    private ChildPurger childPurger;

    /** 把待删除档案的到期时间拨到过去，让"7 天后"这一条在用例里可验证。 */
    private void makeDue(long childId) {
        jdbc.update("UPDATE child SET purge_at = ? WHERE id = ?", System.currentTimeMillis() - 1000, childId);
    }

    // ------------------------------------------------------------------ 详情与编辑

    @Test
    @DisplayName("详情：创建者拿到 canEdit/canDelete，称谓列表含自己")
    void detailForOwner() throws Exception {
        String token = login("cp-owner-1", "13190000001");
        long familyId = createFamily(token, "档案家");
        long childId = addChild(familyId, token, "果果");

        String detail = callAuth(get("/api/families/" + familyId + "/children/" + childId), token, null);
        assertThat(JsonPath.<String>read(detail, "$.data.name")).isEqualTo("果果");
        assertThat(JsonPath.<String>read(detail, "$.data.gender")).isEqualTo("female");
        assertThat(JsonPath.<String>read(detail, "$.data.birthday")).isEqualTo("2025-06-01");
        assertThat(JsonPath.<Boolean>read(detail, "$.data.canEdit")).isTrue();
        assertThat(JsonPath.<Boolean>read(detail, "$.data.canDelete")).isTrue();
        assertThat(JsonPath.<Boolean>read(detail, "$.data.boundAccount")).isFalse();
        assertThat(JsonPath.<Number>read(detail, "$.data.activeDiaryCount").intValue()).isZero();

        List<Map<String, Object>> relations = JsonPath.read(detail, "$.data.relations");
        assertThat(relations).hasSize(1);
        assertThat(relations.get(0).get("role")).as("创建者排第一，其角色档位是 parent").isEqualTo("parent");
        assertThat(relations.get(0).get("mine")).isEqualTo(true);
        assertThat(relations.get(0).get("relation")).isNull();
        assertThat(relations.get(0).get("editable")).isEqualTo(true);
    }

    @Test
    @DisplayName("改名后：我的家庭列表与日记详情里的 childName 都跟着变")
    void renamePropagates() throws Exception {
        String token = login("cp-owner-2", "13190000002");
        long familyId = createFamily(token, "改名家");
        long childId = addChild(familyId, token, "小名");
        long diaryId = postDiaryId(familyId, token, childId, "第一条", null);

        String updated = callAuth(put("/api/families/" + familyId + "/children/" + childId), token,
                "{\"name\":\"大名\",\"gender\":\"male\",\"birthday\":\"2024-01-02\"}");
        assertThat(JsonPath.<String>read(updated, "$.data.name")).isEqualTo("大名");
        assertThat(JsonPath.<String>read(updated, "$.data.gender")).isEqualTo("male");
        assertThat(JsonPath.<String>read(updated, "$.data.birthday")).isEqualTo("2024-01-02");

        List<Map<String, Object>> families = JsonPath.read(
                callAuth(get("/api/families"), token, null), "$.data.families");
        assertThat(childrenOf(byFamilyId(families, familyId)).get(0).get("name")).isEqualTo("大名");

        // 日记里的孩子名是 join 出来的，不是存下来的快照——改名后必须一起变
        String diary = callAuth(get("/api/families/" + familyId + "/diaries/" + diaryId), token, null);
        assertThat(JsonPath.<String>read(diary, "$.data.childName")).isEqualTo("大名");
    }

    @Test
    @DisplayName("编辑权限：开关关闭时家长 403/3007，打开后 200")
    void editRespectsSwitch() throws Exception {
        String owner = login("cp-owner-3", "13190000003");
        long familyId = createFamily(owner, "编辑权限家");
        long childId = addChild(familyId, owner, "果果");
        String parent = login("cp-parent-3", "13190000004");
        joinAsParent(familyId, userIdOf(parent));

        String base = "/api/families/" + familyId + "/children/" + childId;

        // 家长默认有 child.edit（建家庭时的默认值）
        String ok = callAuth(put(base), parent,
                "{\"name\":\"果果\",\"gender\":\"female\",\"birthday\":\"2025-06-01\"}");
        assertThat(JsonPath.<String>read(ok, "$.data.name")).isEqualTo("果果");

        callAuth(put("/api/families/" + familyId + "/role-permissions"), owner,
                "{\"permissions\":[{\"roleCode\":\"parent\",\"permCode\":\"child.edit\",\"allow\":false}]}");

        String denied = callExpect(put(base), 403, parent,
                "{\"name\":\"别人改的\",\"gender\":\"female\",\"birthday\":\"2025-06-01\"}");
        assertThat(JsonPath.<Number>read(denied, "$.code").intValue()).isEqualTo(3007);
        assertThat(JsonPath.<String>read(denied, "$.message")).contains("编辑宝宝档案");

        // 创建者不受开关约束
        String ownerOk = callAuth(put(base), owner,
                "{\"name\":\"创建者改的\",\"gender\":\"female\",\"birthday\":\"2025-06-01\"}");
        assertThat(JsonPath.<String>read(ownerOk, "$.data.name")).isEqualTo("创建者改的");

        // 家长看到的 canEdit 同步变成 false（按钮不该亮着）
        String detail = callAuth(get(base), parent, null);
        assertThat(JsonPath.<Boolean>read(detail, "$.data.canEdit")).isFalse();
    }

    @Test
    @DisplayName("新建默认：小孩不能编辑宝宝档案，创建者打开开关后才能编辑")
    void editDefaultForKid() throws Exception {
        String owner = login("cp-owner-3k", "13190000051");
        long familyId = createFamily(owner, "小孩默认家");
        long childId = addChild(familyId, owner, "果果");

        List<Map<String, Object>> cells = JsonPath.read(
                callAuth(get("/api/families/" + familyId + "/role-permissions"), owner, null),
                "$.data.permissions");
        assertThat(cells.stream()
                .filter(m -> "parent".equals(m.get("roleCode")) && "child.edit".equals(m.get("permCode")))
                .findFirst().orElseThrow().get("allow")).as("家长默认能改档案").isEqualTo(true);
        assertThat(cells.stream()
                .filter(m -> "kid".equals(m.get("roleCode")) && "child.edit".equals(m.get("permCode")))
                .findFirst().orElseThrow().get("allow")).as("新建家庭时小孩默认不能改宝宝档案").isEqualTo(false);

        String kid = login("cp-kid-3k", "13190000052");
        bindKid(familyId, childId, userIdOf(kid), owner);
        String base = "/api/families/" + familyId + "/children/" + childId;

        String denied = callExpect(put(base), 403, kid,
                "{\"name\":\"小孩改的\",\"gender\":\"female\",\"birthday\":\"2025-06-01\"}");
        assertThat(JsonPath.<Number>read(denied, "$.code").intValue()).isEqualTo(3007);
        assertThat(JsonPath.<Boolean>read(callAuth(get(base), kid, null), "$.data.canEdit")).isFalse();

        // 创建者打开小孩开关后即可编辑
        callAuth(put("/api/families/" + familyId + "/role-permissions"), owner,
                "{\"permissions\":[{\"roleCode\":\"kid\",\"permCode\":\"child.edit\",\"allow\":true}]}");
        String ok = callAuth(put(base), kid,
                "{\"name\":\"小孩改的\",\"gender\":\"female\",\"birthday\":\"2025-06-01\"}");
        assertThat(JsonPath.<String>read(ok, "$.data.name")).isEqualTo("小孩改的");
    }

    @Test
    @DisplayName("编辑校验：空名字 1006、未来生日 1007、非法生日格式 1007")
    void editValidation() throws Exception {
        String token = login("cp-owner-4", "13190000005");
        long familyId = createFamily(token, "校验家");
        long childId = addChild(familyId, token, "果果");
        String base = "/api/families/" + familyId + "/children/" + childId;

        String blank = callExpect(put(base), 400, token,
                "{\"name\":\"   \",\"gender\":\"female\",\"birthday\":\"2025-06-01\"}");
        assertThat(JsonPath.<Number>read(blank, "$.code").intValue()).isEqualTo(1006);

        String future = callExpect(put(base), 400, token,
                "{\"name\":\"果果\",\"gender\":\"female\",\"birthday\":\"2099-01-01\"}");
        assertThat(JsonPath.<Number>read(future, "$.code").intValue()).isEqualTo(1007);

        String bad = callExpect(put(base), 400, token,
                "{\"name\":\"果果\",\"gender\":\"female\",\"birthday\":\"2025/06/01\"}");
        assertThat(JsonPath.<Number>read(bad, "$.code").intValue()).isEqualTo(1007);

        // 性别随便传，一律归一成 unknown，不报错（前端有三个选项，但历史数据可能缺）
        String normalized = callAuth(put(base), token,
                "{\"name\":\"果果\",\"gender\":\"其他\",\"birthday\":\"2025-06-01\"}");
        assertThat(JsonPath.<String>read(normalized, "$.data.gender")).isEqualTo("unknown");
    }

    // ------------------------------------------------------------------ 删除

    @Test
    @DisplayName("删除：申请后进入 7 天待删除（仍可见、只读），到期才真正移出家庭")
    void deleteRequiresEmptyDiaries() throws Exception {
        String token = login("cp-owner-5", "13190000006");
        long familyId = createFamily(token, "删除家");
        long childId = addChild(familyId, token, "果果");
        long diaryId = postDiaryId(familyId, token, childId, "第一条", null);
        String base = "/api/families/" + familyId + "/children/" + childId;

        String blocked = callExpect(delete(base), 403, token, null);
        assertThat(JsonPath.<Number>read(blocked, "$.code").intValue()).isEqualTo(3015);
        assertThat(JsonPath.<String>read(blocked, "$.message")).contains("1 条记录");

        // 详情里的计数要能提前告诉用户"为什么不能删"
        String detail = callAuth(get(base), token, null);
        assertThat(JsonPath.<Number>read(detail, "$.data.activeDiaryCount").intValue()).isEqualTo(1);

        // 日记删进回收站后就不再阻断：回收站里的是用户已经主动删过的内容，
        // 拿它挡住"删掉这个孩子"只会让档案永远删不掉（回收站没有彻底删除入口）
        callAuth(delete("/api/families/" + familyId + "/diaries/" + diaryId), token, null);

        // 第一下点击只置待删除：返回整包详情，前端据此画灰罩、标「删除中」、给撤销入口
        String requested = callAuth(delete(base), token, null);
        assertThat(JsonPath.<Boolean>read(requested, "$.data.pendingDelete")).isTrue();
        assertThat(JsonPath.<Number>read(requested, "$.data.purgeAt").longValue())
                .isGreaterThan(System.currentTimeMillis());
        assertThat(JsonPath.<Boolean>read(requested, "$.data.canCancelDelete")).isTrue();
        assertThat(JsonPath.<Boolean>read(requested, "$.data.canDelete")).isFalse();

        // 档案还在：详情可读，家庭列表里也还在（待删除不是"看不见"）
        String pending = callAuth(get(base), token, null);
        assertThat(JsonPath.<Boolean>read(pending, "$.data.pendingDelete")).isTrue();
        List<Map<String, Object>> families = JsonPath.read(
                callAuth(get("/api/families"), token, null), "$.data.families");
        assertThat(childrenOf(byFamilyId(families, familyId))).hasSize(1);
        assertThat(childrenOf(byFamilyId(families, familyId)).get(0).get("pendingDelete")).isEqualTo(true);

        // 重复申请不能重置倒计时
        String again = callExpect(delete(base), 409, token, null);
        assertThat(JsonPath.<Number>read(again, "$.code").intValue()).isEqualTo(5016);

        // 到期前还在；拨快到期时间后由后台任务清理
        assertThat(childPurger.purge().due()).doesNotContain(childId);
        makeDue(childId);
        ChildPurger.Result result = childPurger.purge();
        assertThat(result.due()).contains(childId);
        assertThat(result.finished()).contains(childId);

        String gone = callExpect(get(base), 404, token, null);
        assertThat(JsonPath.<Number>read(gone, "$.code").intValue()).isEqualTo(4005);
        families = JsonPath.read(callAuth(get("/api/families"), token, null), "$.data.families");
        assertThat(childrenOf(byFamilyId(families, familyId))).isEmpty();

        // 真删之后再点删除：404 而不是 200
        String afterPurge = callExpect(delete(base), 404, token, null);
        assertThat(JsonPath.<Number>read(afterPurge, "$.code").intValue()).isEqualTo(4005);
    }

    @Test
    @DisplayName("删除级联：绑定/称谓/接种/生长记录一起逻辑删除，档案 id 不再被占用")
    void deleteCascadesBindingAndRelation() throws Exception {
        String owner = login("cp-owner-6", "13190000007");
        long familyId = createFamily(owner, "级联家");
        long childId = addChild(familyId, owner, "果果");
        String parent = login("cp-parent-6", "13190000008");
        long parentUserId = userIdOf(parent);
        joinAsParent(familyId, parentUserId);

        // 造一条"已绑定 kid"与一条称谓：直接写库，因为 kid 邀请走的是完整邀请流程
        long kidUserId = userIdOf(login("cp-kid-6", "13190000009"));
        jdbc.update("INSERT INTO child_account_binding(family_id, child_id, user_id, bound_by, bound_at, deleted_seq) "
                + "VALUES (?, ?, ?, ?, ?, 0)", familyId, childId, kidUserId, owner, System.currentTimeMillis());
        jdbc.update("INSERT INTO family_member_child_relation(family_id, member_id, child_id, relation, "
                + "created_by, created_at, deleted_seq) VALUES (?, ?, ?, '妈妈', ?, ?, 0)",
                familyId, 1L, childId, owner, System.currentTimeMillis());

        // 孩子名下的两张内容表：建档已物化 22 剂接种计划，再录一条身高
        callAuth(post("/api/families/" + familyId + "/children/" + childId + "/growth"), owner,
                "{\"measuredOn\":\"2026-04-10\",\"heightCm\":68.4}");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM child_vaccination "
                + "WHERE child_id = ? AND deleted_seq = 0", Integer.class, childId)).isEqualTo(22);

        String detail = callAuth(get("/api/families/" + familyId + "/children/" + childId), owner, null);
        assertThat(JsonPath.<Boolean>read(detail, "$.data.boundAccount")).isTrue();

        callAuth(delete("/api/families/" + familyId + "/children/" + childId), owner, null);

        // 待删除期间绑定、称谓、接种、生长记录都保留：档案还在，7 天里随时可能撤销，
        // 提前拆数据就没有东西可恢复了
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM child_account_binding WHERE child_id = ? AND deleted_seq = 0",
                Integer.class, childId)).isEqualTo(1);
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM family_member_child_relation WHERE child_id = ? AND deleted_seq = 0",
                Integer.class, childId)).isEqualTo(1);
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM child_vaccination WHERE child_id = ? AND deleted_seq = 0",
                Integer.class, childId)).as("冷静期内接种史还在").isEqualTo(22);

        makeDue(childId);
        childPurger.purge();

        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM child_account_binding WHERE child_id = ? AND deleted_seq = 0",
                Integer.class, childId)).as("绑定必须一起清掉，否则这个档案 id 永远绑不上").isZero();
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM family_member_child_relation WHERE child_id = ? AND deleted_seq = 0",
                Integer.class, childId)).isZero();
        // 档案没了以后，查询一律先 requireChild，这些行再没有入口——不清就是永久的孤儿行
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM child_vaccination WHERE child_id = ? AND deleted_seq = 0",
                Integer.class, childId)).as("接种计划跟着档案走").isZero();
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM growth_record WHERE child_id = ? AND deleted_seq = 0",
                Integer.class, childId)).as("生长记录跟着档案走").isZero();
    }

    @Test
    @DisplayName("删除权限：家长 403/3007，非成员 404/4004")
    void deleteIsOwnerOnly() throws Exception {
        String owner = login("cp-owner-7", "13190000010");
        long familyId = createFamily(owner, "删除权限家");
        long childId = addChild(familyId, owner, "果果");
        String parent = login("cp-parent-7", "13190000011");
        joinAsParent(familyId, userIdOf(parent));

        String base = "/api/families/" + familyId + "/children/" + childId;

        String denied = callExpect(delete(base), 403, parent, null);
        assertThat(JsonPath.<Number>read(denied, "$.code").intValue()).isEqualTo(3007);

        String outsider = login("cp-outsider-7", "13190000012");
        String notMember = callExpect(delete(base), 404, outsider, null);
        assertThat(JsonPath.<Number>read(notMember, "$.code").intValue()).isEqualTo(4004);
    }

    @Test
    @DisplayName("待删除只读：编辑/发日记/称谓/解绑/重排/恢复都被 3020 拦，创建者可撤销")
    void pendingChildIsReadOnlyAndCancelable() throws Exception {
        String owner = login("cp-owner-5r", "13190000070");
        long familyId = createFamily(owner, "只读家");
        long childId = addChild(familyId, owner, "果果");
        String parent = login("cp-parent-5r", "13190000071");
        joinAsParent(familyId, userIdOf(parent));

        long diaryId = postDiaryId(familyId, owner, childId, "准备进回收站", null);
        callAuth(delete("/api/families/" + familyId + "/diaries/" + diaryId), owner, null);

        String base = "/api/families/" + familyId + "/children/" + childId;
        String pending = callAuth(delete(base), owner, null);
        assertThat(JsonPath.<Boolean>read(pending, "$.data.pendingDelete")).isTrue();

        // 待删除不是"看不见"：创建者与家长都能读详情，但所有写按钮都熄了
        for (String token : List.of(owner, parent)) {
            String detail = callAuth(get(base), token, null);
            assertThat(JsonPath.<Boolean>read(detail, "$.data.pendingDelete")).isTrue();
            assertThat(JsonPath.<Boolean>read(detail, "$.data.canEdit")).isFalse();
            assertThat(JsonPath.<Boolean>read(detail, "$.data.canDelete")).isFalse();
            assertThat(JsonPath.<Boolean>read(detail, "$.data.canUnbind")).isFalse();
            assertThat(JsonPath.<Boolean>read(detail, "$.data.canSetRelation")).isFalse();
        }
        assertThat(JsonPath.<Boolean>read(callAuth(get(base), owner, null),
                "$.data.canCancelDelete")).isTrue();
        assertThat(JsonPath.<Boolean>read(callAuth(get(base), parent, null),
                "$.data.canCancelDelete")).isFalse();

        String update = callExpect(put(base), 403, owner,
                "{\"name\":\"改不了\",\"gender\":\"female\",\"birthday\":\"2025-06-01\"}");
        assertThat(JsonPath.<Number>read(update, "$.code").intValue()).isEqualTo(3020);

        String postDiary = callExpect(post("/api/families/" + familyId + "/diaries"), 403, owner,
                "{\"childId\":" + childId + ",\"title\":\"不能发\"}");
        assertThat(JsonPath.<Number>read(postDiary, "$.code").intValue()).isEqualTo(3020);

        long ownerMemberId = jdbc.queryForObject(
                "SELECT owner_member_id FROM family WHERE id = ?", Long.class, familyId);
        String relation = callExpect(put(base + "/relations/" + ownerMemberId), 403, owner,
                "{\"relation\":\"妈妈\"}");
        assertThat(JsonPath.<Number>read(relation, "$.code").intValue()).isEqualTo(3020);

        String unbind = callExpect(delete(base + "/binding"), 403, owner, null);
        assertThat(JsonPath.<Number>read(unbind, "$.code").intValue()).isEqualTo(3020);

        String reorder = callExpect(put("/api/families/" + familyId + "/children/order"), 403, owner,
                "{\"childIds\":[" + childId + "]}");
        assertThat(JsonPath.<Number>read(reorder, "$.code").intValue()).isEqualTo(3020);

        // 恢复回收站日记会把活跃内容重新挂回这个孩子，必须与发新日记一起堵住
        String restore = callExpect(post("/api/families/" + familyId + "/diaries/"
                + diaryId + "/restore"), 403, owner, null);
        assertThat(JsonPath.<Number>read(restore, "$.code").intValue()).isEqualTo(3020);

        String parentCancel = callExpect(post(base + "/cancel-delete"), 403, parent, null);
        assertThat(JsonPath.<Number>read(parentCancel, "$.code").intValue()).isEqualTo(3007);

        String restored = callAuth(post(base + "/cancel-delete"), owner, null);
        assertThat(JsonPath.<Boolean>read(restored, "$.data.pendingDelete")).isFalse();
        assertThat(JsonPath.<Boolean>read(restored, "$.data.canEdit")).isTrue();
        assertThat(JsonPath.<Boolean>read(restored, "$.data.canCancelDelete")).isFalse();
        assertThat(JsonPath.<Number>read(restored, "$.data.purgeAt")).isNull();

        // 撤销后写路径恢复，后台也不会再把这条当成待清理
        callAuth(put(base), owner, "{\"name\":\"撤销后能改\",\"gender\":\"female\","
                + "\"birthday\":\"2025-06-01\"}");
        assertThat(childPurger.purge().due()).doesNotContain(childId);

        String duplicateCancel = callExpect(post(base + "/cancel-delete"), 409, owner, null);
        assertThat(JsonPath.<Number>read(duplicateCancel, "$.code").intValue()).isEqualTo(5017);
    }

    @Test
    @DisplayName("越权：别人家的 childId 用我的 familyId 访问 → 404/4005")
    void childOfAnotherFamilyIsNotFound() throws Exception {
        String mine = login("cp-owner-8", "13190000013");
        long myFamily = createFamily(mine, "我家");
        String other = login("cp-owner-9", "13190000014");
        long otherFamily = createFamily(other, "他家");
        long otherChild = addChild(otherFamily, other, "别人家孩子");

        // 用我的 familyId + 他家的 childId：家庭鉴权先过，档案反查归属失败
        String crossed = callExpect(get("/api/families/" + myFamily + "/children/" + otherChild),
                404, mine, null);
        assertThat(JsonPath.<Number>read(crossed, "$.code").intValue()).isEqualTo(4005);
    }

    @Test
    @DisplayName("冷静期：详情仍可读，编辑被 3012 拦")
    void frozenFamilyIsReadOnly() throws Exception {
        String token = login("cp-owner-10", "13190000015");
        long familyId = createFamily(token, "冷静期家");
        long childId = addChild(familyId, token, "果果");
        String base = "/api/families/" + familyId + "/children/" + childId;

        callAuth(post("/api/families/" + familyId + "/delete-request"), token,
                "{\"confirmName\":\"冷静期家\"}");

        String detail = callAuth(get(base), token, null);
        assertThat(JsonPath.<Boolean>read(detail, "$.data.canEdit")).isFalse();
        assertThat(JsonPath.<Boolean>read(detail, "$.data.canDelete")).isFalse();

        String denied = callExpect(put(base), 403, token,
                "{\"name\":\"改不了\",\"gender\":\"female\",\"birthday\":\"2025-06-01\"}");
        assertThat(JsonPath.<Number>read(denied, "$.code").intValue()).isEqualTo(3012);
    }

    // ------------------------------------------------------------------ 解绑小孩账号

    @Test
    @DisplayName("解绑：绑定/称谓一起清，账号被请出家庭，档案可以重新被绑定")
    void unbindReleasesChildAndKicksAccount() throws Exception {
        String owner = login("cp-owner-15", "13190000022");
        long familyId = createFamily(owner, "解绑家");
        long childId = addChild(familyId, owner, "果果");
        long diaryId = postDiaryId(familyId, owner, childId, "解绑前的记录", null);
        String kid = login("cp-kid-15", "13190000023");
        long kidUserId = userIdOf(kid);
        bindKid(familyId, childId, kidUserId, owner);

        String before = callAuth(get("/api/families/" + familyId + "/children/" + childId), owner, null);
        assertThat(JsonPath.<Boolean>read(before, "$.data.boundAccount")).isTrue();
        assertThat(JsonPath.<Boolean>read(before, "$.data.canUnbind")).isTrue();

        String after = callAuth(delete("/api/families/" + familyId + "/children/" + childId + "/binding"),
                owner, null);
        assertThat(JsonPath.<Boolean>read(after, "$.data.boundAccount")).isFalse();
        assertThat(JsonPath.<Boolean>read(after, "$.data.canUnbind")).isFalse();

        // 绑定与"本人"关系一起清掉：只清一边会让这个档案再也绑不上、或留下一个不存在的人
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM child_account_binding WHERE child_id = ? AND deleted_seq = 0",
                Integer.class, childId)).isZero();
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM family_member_child_relation WHERE child_id = ? AND deleted_seq = 0",
                Integer.class, childId)).isZero();

        // 账号被请出家庭：kid 留在家里但没有宝宝 = 02 §S7 要消灭的中间态。
        // 离开的成员行会被置 deleted_seq（腾出 ux_member 让同一个人能重新加入），所以这里按 <>0 查
        assertThat(jdbc.queryForObject(
                "SELECT status FROM family_member WHERE family_id = ? AND user_id = ? AND deleted_seq <> 0",
                String.class, familyId, kidUserId)).isEqualTo("removed");
        assertThat(jdbc.queryForObject(
                "SELECT exit_reason FROM family_member WHERE family_id = ? AND user_id = ? AND deleted_seq <> 0",
                String.class, familyId, kidUserId)).isEqualTo("unbind");
        assertThat(jdbc.queryForObject("SELECT member_count FROM family WHERE id = ?",
                Integer.class, familyId)).as("人数要跟着重算").isEqualTo(1);

        // 内容不跟着人走：日记还在，作者还是原来的账号
        String diary = callAuth(get("/api/families/" + familyId + "/diaries/" + diaryId), owner, null);
        assertThat(JsonPath.<Number>read(diary, "$.data.id").longValue()).isEqualTo(diaryId);

        // 解绑后**同一个账号**可以重新绑定：绑定表与成员表的唯一索引都在 deleted_seq 上，
        // 逻辑删除的行不该挡路。这条同时是 markLeft 置 deleted_seq 的回归测试——
        // 只改 status 的话，这里会撞 ux_member，报出一个"宝宝档案已被绑定"的错
        bindKid(familyId, childId, kidUserId, owner);
        String rebound = callAuth(get("/api/families/" + familyId + "/children/" + childId), owner, null);
        assertThat(JsonPath.<Boolean>read(rebound, "$.data.boundAccount")).isTrue();
    }

    @Test
    @DisplayName("解绑权限与边界：没绑定 409/5010，家长 403/3007，冷静期 403/3012")
    void unbindPermissions() throws Exception {
        String owner = login("cp-owner-17", "13190000025");
        long familyId = createFamily(owner, "解绑权限家");
        long childId = addChild(familyId, owner, "果果");
        String base = "/api/families/" + familyId + "/children/" + childId + "/binding";

        String noBinding = callExpect(delete(base), 409, owner, null);
        assertThat(JsonPath.<Number>read(noBinding, "$.code").intValue()).isEqualTo(5010);

        bindKid(familyId, childId, userIdOf(login("cp-kid-17", "13190000026")), owner);

        String parent = login("cp-parent-17", "13190000027");
        joinAsParent(familyId, userIdOf(parent));
        String denied = callExpect(delete(base), 403, parent, null);
        assertThat(JsonPath.<Number>read(denied, "$.code").intValue()).isEqualTo(3007);

        String outsider = login("cp-outsider-17", "13190000028");
        String notMember = callExpect(delete(base), 404, outsider, null);
        assertThat(JsonPath.<Number>read(notMember, "$.code").intValue()).isEqualTo(4004);

        // 冷静期：详情仍可读，canUnbind 变 false，解绑被 3012 拦
        callAuth(post("/api/families/" + familyId + "/delete-request"), owner,
                "{\"confirmName\":\"解绑权限家\"}");
        String frozenDetail = callAuth(get("/api/families/" + familyId + "/children/" + childId), owner, null);
        assertThat(JsonPath.<Boolean>read(frozenDetail, "$.data.canUnbind")).isFalse();
        String frozen = callExpect(delete(base), 403, owner, null);
        assertThat(JsonPath.<Number>read(frozen, "$.code").intValue()).isEqualTo(3012);
    }

    // ------------------------------------------------------------------ 称谓

    @Test
    @DisplayName("称谓：设两次只有一行，清空写 null 而不是空串")
    void relationUpsert() throws Exception {
        String owner = login("cp-owner-11", "13190000016");
        long familyId = createFamily(owner, "称谓家");
        long childId = addChild(familyId, owner, "果果");
        long ownerMemberId = jdbc.queryForObject(
                "SELECT owner_member_id FROM family WHERE id = ?", Long.class, familyId);
        String base = "/api/families/" + familyId + "/children/" + childId
                + "/relations/" + ownerMemberId;

        String first = callAuth(put(base), owner, "{\"relation\":\"妈妈\"}");
        assertThat(JsonPath.<List<Map<String, Object>>>read(first, "$.data.relations").get(0)
                .get("relation")).isEqualTo("妈妈");

        String second = callAuth(put(base), owner, "{\"relation\":\"爸爸\"}");
        List<Map<String, Object>> relations = JsonPath.read(second, "$.data.relations");
        assertThat(relations).hasSize(1);
        assertThat(relations.get(0).get("relation")).isEqualTo("爸爸");
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM family_member_child_relation WHERE child_id = ? AND deleted_seq = 0",
                Integer.class, childId)).as("upsert 不能变成 append").isEqualTo(1);

        // 清空：null 与空串都归一成 NULL（不是空串——"有没有设过"只该有一种表示）
        String cleared = callAuth(put(base), owner, "{\"relation\":null}");
        assertThat(JsonPath.<List<Map<String, Object>>>read(cleared, "$.data.relations").get(0)
                .get("relation")).isNull();
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM family_member_child_relation "
                        + "WHERE child_id = ? AND relation = ''", Integer.class, childId)).isZero();

        String blankAgain = callAuth(put(base), owner, "{\"relation\":\"   \"}");
        assertThat(JsonPath.<List<Map<String, Object>>>read(blankAgain, "$.data.relations").get(0)
                .get("relation")).isNull();
    }

    @Test
    @DisplayName("称谓权限：只有创建者能改，家长改自己那条也是 403/3007")
    void relationPermission() throws Exception {
        String owner = login("cp-owner-12", "13190000017");
        long familyId = createFamily(owner, "称谓权限家");
        long childId = addChild(familyId, owner, "果果");
        String parent = login("cp-parent-12", "13190000018");
        long parentUserId = userIdOf(parent);
        joinAsParent(familyId, parentUserId);

        long ownerMemberId = jdbc.queryForObject(
                "SELECT owner_member_id FROM family WHERE id = ?", Long.class, familyId);
        long parentMemberId = jdbc.queryForObject(
                "SELECT id FROM family_member WHERE family_id = ? AND user_id = ?", Long.class,
                familyId, parentUserId);
        String childBase = "/api/families/" + familyId + "/children/" + childId;

        // 家长改自己：403。页面上称谓区只对创建者渲染，服务端必须同口径，
        // 否则绕过前端直接发请求仍能改，两处判定永远对不上
        String self = callExpect(put(childBase + "/relations/" + parentMemberId), 403, parent,
                "{\"relation\":\"爸爸\"}");
        assertThat(JsonPath.<Number>read(self, "$.code").intValue()).isEqualTo(3007);

        // 改别人：403
        String other = callExpect(put(childBase + "/relations/" + ownerMemberId), 403, parent,
                "{\"relation\":\"奶奶\"}");
        assertThat(JsonPath.<Number>read(other, "$.code").intValue()).isEqualTo(3007);

        // 创建者能改任何人
        String byOwner = callAuth(put(childBase + "/relations/" + parentMemberId), owner,
                "{\"relation\":\"爸爸\"}");
        assertThat(JsonPath.<List<Map<String, Object>>>read(byOwner, "$.data.relations").stream()
                .filter(m -> ((Number) m.get("memberId")).longValue() == parentMemberId)
                .findFirst().orElseThrow().get("relation")).isEqualTo("爸爸");
    }

    @Test
    @DisplayName("称谓校验：超过 10 字 400/1027；不存在的成员 404/4008")
    void relationValidation() throws Exception {
        String owner = login("cp-owner-13", "13190000019");
        long familyId = createFamily(owner, "称谓校验家");
        long childId = addChild(familyId, owner, "果果");
        long ownerMemberId = jdbc.queryForObject(
                "SELECT owner_member_id FROM family WHERE id = ?", Long.class, familyId);
        String base = "/api/families/" + familyId + "/children/" + childId + "/relations/";

        String tooLong = callExpect(put(base + ownerMemberId), 400, owner,
                "{\"relation\":\"这是一个特别特别特别长的称谓\"}");
        assertThat(JsonPath.<Number>read(tooLong, "$.code").intValue()).isEqualTo(1027);

        String noMember = callExpect(put(base + 999999L), 404, owner, "{\"relation\":\"妈妈\"}");
        assertThat(JsonPath.<Number>read(noMember, "$.code").intValue()).isEqualTo(4008);

        // 自定义称谓不再接受：前端只给固定候选，「其他」落库成"家人"
        String custom = callExpect(put(base + ownerMemberId), 400, owner, "{\"relation\":\"干妈\"}");
        assertThat(JsonPath.<Number>read(custom, "$.code").intValue()).isEqualTo(1042);
        String familyValue = callAuth(put(base + ownerMemberId), owner, "{\"relation\":\"家人\"}");
        assertThat(JsonPath.<List<Map<String, Object>>>read(familyValue, "$.data.relations").get(0)
                .get("relation")).isEqualTo("家人");
    }

    @Test
    @DisplayName("称谓列表：成员进来就有自己那一行（没有关系行时也不能是空的）")
    void relationListCoversEveryMember() throws Exception {
        String owner = login("cp-owner-14", "13190000020");
        long familyId = createFamily(owner, "称谓列表家");
        long childId = addChild(familyId, owner, "果果");
        String parent = login("cp-parent-14", "13190000021");
        joinAsParent(familyId, userIdOf(parent));

        String detail = callAuth(get("/api/families/" + familyId + "/children/" + childId), owner, null);
        List<Map<String, Object>> relations = JsonPath.read(detail, "$.data.relations");
        // 从成员表出发 LEFT JOIN 关系表：新家庭一条关系行都没有，但这里必须有两行
        assertThat(relations).hasSize(2);
        // 创建者排第一：排序靠 is_owner，不靠 role —— role 里已经没有 owner 这个值了
        assertThat(relations.stream().map(m -> m.get("role")))
                .containsExactly("parent", "parent");
        assertThat(relations.get(0).get("mine")).as("第一行是创建者自己").isEqualTo(true);
        assertThat(relations).allMatch(m -> m.get("relation") == null);
    }

    @Test
    @DisplayName("头像背景：整包保存本家庭的图，详情回填 fileId 与地址；别人的图 400/1028")
    void childImages() throws Exception {
        String owner = login("cp-owner-img", "13190000061");
        long familyId = createFamily(owner, "图片档案家");
        long childId = addChild(familyId, owner, "果果");
        long fileId = uploadImage(familyId, owner);

        String saved = callAuth(put("/api/families/" + familyId + "/children/" + childId), owner,
                "{\"name\":\"果果\",\"gender\":\"female\",\"birthday\":\"2025-06-01\","
                        + "\"avatarFileId\":" + fileId + ",\"backgroundFileId\":" + fileId + ","
                        + "\"avatarFocusX\":0.25,\"avatarFocusY\":0.75,\"avatarZoom\":2.5,"
                        + "\"backgroundFocusX\":0.6,\"backgroundFocusY\":0.4,\"backgroundZoom\":1.8}");
        assertThat(JsonPath.<Number>read(saved, "$.data.avatarFileId").longValue()).isEqualTo(fileId);
        assertThat(JsonPath.<Number>read(saved, "$.data.backgroundFileId").longValue()).isEqualTo(fileId);
        assertThat(JsonPath.<String>read(saved, "$.data.avatarUrl")).contains("/files/");
        // 焦点与倍率原样回填：头像与背景各自独立
        assertThat(JsonPath.<Number>read(saved, "$.data.avatarFocusX").doubleValue()).isEqualTo(0.25);
        assertThat(JsonPath.<Number>read(saved, "$.data.avatarFocusY").doubleValue()).isEqualTo(0.75);
        assertThat(JsonPath.<Number>read(saved, "$.data.avatarZoom").doubleValue()).isEqualTo(2.5);
        assertThat(JsonPath.<Number>read(saved, "$.data.backgroundFocusX").doubleValue()).isEqualTo(0.6);
        assertThat(JsonPath.<Number>read(saved, "$.data.backgroundFocusY").doubleValue()).isEqualTo(0.4);
        assertThat(JsonPath.<Number>read(saved, "$.data.backgroundZoom").doubleValue()).isEqualTo(1.8);

        // 焦点越界 / 缺失一律回落居中 0.5，倍率夹在 1..4，不让一个坐标把整包保存弄失败
        String focusClamped = callAuth(put("/api/families/" + familyId + "/children/" + childId), owner,
                "{\"name\":\"果果\",\"gender\":\"female\",\"birthday\":\"2025-06-01\","
                        + "\"avatarFocusX\":9,\"avatarFocusY\":-3,"
                        + "\"avatarZoom\":0.2,\"backgroundZoom\":99}");
        assertThat(JsonPath.<Number>read(focusClamped, "$.data.avatarFocusX").doubleValue()).isEqualTo(1.0);
        assertThat(JsonPath.<Number>read(focusClamped, "$.data.avatarFocusY").doubleValue()).isEqualTo(0.0);
        assertThat(JsonPath.<Number>read(focusClamped, "$.data.avatarZoom").doubleValue()).isEqualTo(1.0);
        assertThat(JsonPath.<Number>read(focusClamped, "$.data.backgroundZoom").doubleValue()).isEqualTo(4.0);
        String focusDefault = callAuth(put("/api/families/" + familyId + "/children/" + childId), owner,
                "{\"name\":\"果果\",\"gender\":\"female\",\"birthday\":\"2025-06-01\"}");
        assertThat(JsonPath.<Number>read(focusDefault, "$.data.avatarFocusX").doubleValue()).isEqualTo(0.5);
        assertThat(JsonPath.<Number>read(focusDefault, "$.data.avatarZoom").doubleValue()).isEqualTo(1.0);

        // 只改名字但把图片字段丢了 = 整包清空，这是刻意的整包语义
        String cleared = callAuth(put("/api/families/" + familyId + "/children/" + childId), owner,
                "{\"name\":\"果果\",\"gender\":\"female\",\"birthday\":\"2025-06-01\"}");
        Object clearedAvatar = JsonPath.read(cleared, "$.data.avatarFileId");
        assertThat(clearedAvatar).isNull();

        String other = login("cp-other-img", "13190000062");
        long otherFamily = createFamily(other, "别人家");
        long otherFile = uploadImage(otherFamily, other);
        String denied = callExpect(put("/api/families/" + familyId + "/children/" + childId), 400, owner,
                "{\"name\":\"果果\",\"gender\":\"female\",\"birthday\":\"2025-06-01\","
                        + "\"avatarFileId\":" + otherFile + "}");
        assertThat(JsonPath.<Number>read(denied, "$.code").intValue()).isEqualTo(1028);
    }

    @Test
    @DisplayName("排序：整包重排改 sort_order 不改 birth_order；集合不一致 409/5013")
    void reorderChildren() throws Exception {
        String owner = login("cp-owner-sort", "13190000063");
        long familyId = createFamily(owner, "排序家");
        long a = addChild(familyId, owner, "老大");
        long b = addChild(familyId, owner, "老二");
        long c = addChild(familyId, owner, "老三");

        String first = callAuth(get("/api/families"), owner, null);
        List<Map<String, Object>> children = JsonPath.read(first, "$.data.families[0].children");
        assertThat(children).extracting(m -> ((Number) m.get("id")).longValue())
                .containsExactly(a, b, c);
        assertThat(children).extracting(m -> m.get("sortOrder")).containsExactly(1, 2, 3);

        String reordered = callAuth(put("/api/families/" + familyId + "/children/order"), owner,
                "{\"childIds\":[" + c + "," + a + "," + b + "]}");
        List<Number> reorderedIds = JsonPath.read(reordered, "$.data.childIds");
        assertThat(reorderedIds).extracting(Number::longValue).containsExactly(c, a, b);

        String after = callAuth(get("/api/families"), owner, null);
        List<Map<String, Object>> rows = JsonPath.read(after, "$.data.families[0].children");
        assertThat(rows).extracting(m -> ((Number) m.get("id")).longValue())
                .containsExactly(c, a, b);
        assertThat(rows).extracting(m -> m.get("sortOrder")).containsExactly(1, 2, 3);
        // birth_order 是"第几个宝宝"，拖顺序不能改写它
        assertThat(rows).extracting(m -> m.get("birthOrder")).containsExactly(3, 1, 2);

        String stale = callExpect(put("/api/families/" + familyId + "/children/order"), 409, owner,
                "{\"childIds\":[" + a + "," + b + "]}");
        assertThat(JsonPath.<Number>read(stale, "$.code").intValue()).isEqualTo(5015);
    }

    private long uploadImage(long familyId, String token) throws Exception {
        BufferedImage image = new BufferedImage(4, 3, BufferedImage.TYPE_INT_RGB);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(image, "png", out);
        MockMultipartFile part = new MockMultipartFile("file", "child.png", "image/png", out.toByteArray());
        String body = mvc.perform(multipart("/api/families/" + familyId + "/files/images").file(part)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        return JsonPath.<Number>read(body, "$.data.fileId").longValue();
    }

    /**
     * 造一条"kid 已绑定到档案"的完整状态：成员行 + 绑定 + "本人"关系。
     *
     * <p>不走真实邀请流程是因为那条链路已经被 {@code MemberInviteE2ETest} 覆盖，
     * 这里要的是"已经绑定好了"这个起点；直接写库能把失败点收敛到解绑本身。
     */
    private void bindKid(long familyId, long childId, long kidUserId, String operatorToken) throws Exception {
        long operatorId = userIdOf(operatorToken);
        long now = System.currentTimeMillis();
        jdbc.update("INSERT INTO family_member(family_id, user_id, role, status, joined_at, deleted_seq) "
                + "VALUES (?, ?, 'kid', 'active', ?, 0)", familyId, kidUserId, now);
        // 单独查 id 而不是 INSERT ... RETURNING：JdbcTemplate 对后者的支持依赖驱动，
        // 而这里要的只是"刚插进去那行"，多一次主键查询换来测试在任何 JDBC 版本上都一样
        long memberId = jdbc.queryForObject(
                "SELECT id FROM family_member WHERE family_id = ? AND user_id = ? AND deleted_seq = 0",
                Long.class, familyId, kidUserId);
        jdbc.update("INSERT INTO child_account_binding(family_id, child_id, user_id, bound_by, bound_at, deleted_seq) "
                + "VALUES (?, ?, ?, ?, ?, 0)", familyId, childId, kidUserId, operatorId, now);
        jdbc.update("INSERT INTO family_member_child_relation(family_id, member_id, child_id, relation, "
                + "created_by, created_at, deleted_seq) VALUES (?, ?, ?, '本人', ?, ?, 0)",
                familyId, memberId, childId, kidUserId, now);
    }
}
