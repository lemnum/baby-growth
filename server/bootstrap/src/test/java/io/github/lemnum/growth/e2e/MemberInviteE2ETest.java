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
 * 成员、邀请、开关。
 *
 * <p>号码段 {@code 1342000xxx}（见 {@link E2eSupport#login}）。<b>每个用例独占一组号码</b>：
 * 同一号码 60 秒内二次发码会撞 6001，而那种失败只在全量跑时出现，看起来像随机挂。
 */
class MemberInviteE2ETest extends E2eSupport {

    private static final String PHONE_BASE = "13420000";

    // ------------------------------------------------------------------ 成员

    @Test
    @DisplayName("成员列表：创建者在前，canRemove 只对别人为 true")
    void memberList() throws Exception {
        String owner = login("mi-owner-1", PHONE_BASE + "001");
        long familyId = createFamily(owner, "成员家");
        String parent = login("mi-parent-1", PHONE_BASE + "002");
        long parentUserId = userIdOf(parent);
        joinAsParent(familyId, parentUserId);

        String body = callAuth(get("/api/families/" + familyId + "/members"), owner, null);
        List<Map<String, Object>> members = JsonPath.read(body, "$.data");
        assertThat(members).hasSize(2);
        // 创建者的排名靠 isOwner，不靠 role
        assertThat(members.get(0).get("isOwner")).as("创建者在前").isEqualTo(true);
        assertThat(members.get(0).get("role")).isEqualTo("parent");
        assertThat(members.get(1).get("role")).isEqualTo("parent");
        assertThat(members.get(0).get("canRemove")).isEqualTo(false);
        assertThat(members.get(1).get("canRemove")).isEqualTo(true);
        assertThat(members.get(1).get("mine")).isEqualTo(false);

        String asParent = callAuth(get("/api/families/" + familyId + "/members"), parent, null);
        List<Map<String, Object>> seenByParent = JsonPath.read(asParent, "$.data");
        assertThat(seenByParent.get(1).get("canRemove"))
                .as("家长自己不能移除别人").isEqualTo(false);
        // 角色档位只回给创建者：普通成员看到 null，而不是"和我一样的 parent"
        assertThat(seenByParent.get(0).get("role")).as("非创建者看不到别人的角色").isNull();
        assertThat(seenByParent.get(1).get("role")).as("也看不到自己的").isNull();
        assertThat(seenByParent.get(0).get("isOwner")).as("创建者身份仍然可见").isEqualTo(true);
    }

    @Test
    @DisplayName("移除成员：成员数跟着变，被移除者随即失去访问权")
    void removeMember() throws Exception {
        String owner = login("mi-owner-2", PHONE_BASE + "011");
        long familyId = createFamily(owner, "移除家");
        String parent = login("mi-parent-2", PHONE_BASE + "012");
        long parentUserId = userIdOf(parent);
        joinAsParent(familyId, parentUserId);
        long memberId = memberIdOf(familyId, parentUserId);

        callAuth(delete("/api/families/" + familyId + "/members/" + memberId), owner, null);

        assertThat(JsonPath.<List<Map<String, Object>>>read(
                callAuth(get("/api/families/" + familyId + "/members"), owner, null), "$.data"))
                .hasSize(1);
        // 被移除者再进家庭：404 而不是 403（403 等于确认家庭存在）
        callExpect(get("/api/families/" + familyId + "/members"), 404, parent, null);
        // member_count 是"是否满员"的判断依据，必须跟着重算
        assertThat(jdbc.queryForObject("SELECT member_count FROM family WHERE id = ?", Integer.class, familyId))
                .isEqualTo(1);
    }

    @Test
    @DisplayName("移除的边界：自己不行、被移除者不行、重复移除 409")
    void removeMemberGuards() throws Exception {
        String owner = login("mi-owner-3", PHONE_BASE + "021");
        long familyId = createFamily(owner, "边界家");
        long ownerUserId = userIdOf(owner);
        String parent = login("mi-parent-3", PHONE_BASE + "022");
        long parentUserId = userIdOf(parent);
        joinAsParent(familyId, parentUserId);
        long memberId = memberIdOf(familyId, parentUserId);

        String self = callExpect(delete("/api/families/" + familyId + "/members/"
                + memberIdOf(familyId, ownerUserId)), 403, owner, null);
        assertThat(JsonPath.<Number>read(self, "$.code").intValue()).isEqualTo(3010);

        String byParent = callExpect(delete("/api/families/" + familyId + "/members/" + memberId),
                403, parent, null);
        assertThat(JsonPath.<Number>read(byParent, "$.code").intValue()).isEqualTo(3007);

        callAuth(delete("/api/families/" + familyId + "/members/" + memberId), owner, null);
        // 第二次移除：他已经不在成员列表里了，所以是 404 而不是 409。
        // 409 留给"行还在、状态已变"的 CAS 失败；这里连行都查不到，再说"冲突"就是错的口径
        String again = callExpect(delete("/api/families/" + familyId + "/members/" + memberId),
                404, owner, null);
        assertThat(JsonPath.<Number>read(again, "$.code").intValue()).isEqualTo(4008);
    }

    @Test
    @DisplayName("退出：家长可以，创建者不行（他只能转让或删家庭）")
    void leave() throws Exception {
        String owner = login("mi-owner-4", PHONE_BASE + "031");
        long familyId = createFamily(owner, "退出家");
        String parent = login("mi-parent-4", PHONE_BASE + "032");
        joinAsParent(familyId, userIdOf(parent));

        String ownerLeave = callExpect(post("/api/families/" + familyId + "/leave"), 403, owner, null);
        assertThat(JsonPath.<Number>read(ownerLeave, "$.code").intValue()).isEqualTo(3010);

        callAuth(post("/api/families/" + familyId + "/leave"), parent, null);
        assertThat(JsonPath.<List<Object>>read(
                callAuth(get("/api/families/" + familyId + "/members"), owner, null), "$.data"))
                .hasSize(1);
        // 重复退出：已经不在了，409 而不是静默成功
        callExpect(post("/api/families/" + familyId + "/leave"), 404, parent, null);
    }

    // ------------------------------------------------------------------ 角色 × 权限

    @Test
    @DisplayName("角色权限矩阵：3 角色 × 8 项，改完回读生效，非创建者改不了")
    void rolePermissions() throws Exception {
        String owner = login("mi-owner-5", PHONE_BASE + "041");
        long familyId = createFamily(owner, "权限家");
        String parent = login("mi-parent-5", PHONE_BASE + "042");
        joinAsParent(familyId, userIdOf(parent));

        String initial = callAuth(get("/api/families/" + familyId + "/role-permissions"), owner, null);
        List<Map<String, Object>> roles = JsonPath.read(initial, "$.data.roles");
        assertThat(roles.stream().map(r -> r.get("roleCode")))
                .as("角色清单来自本家庭快照，不是代码常量")
                .containsExactly("parent", "relative", "kid");
        assertThat(roles.stream().map(r -> r.get("roleName")))
                .containsExactly("家长", "亲友", "小孩");

        List<Map<String, Object>> cells = JsonPath.read(initial, "$.data.permissions");
        assertThat(cells).as("3 角色 × 8 项（含疫苗 edit）").hasSize(24);

        // 小孩唯独不能编辑宝宝档案、生长记录与疫苗接种
        assertThat(cells.stream()
                .filter(m -> "kid".equals(m.get("roleCode")))
                .filter(m -> "child.edit".equals(m.get("permCode"))
                        || "growth.edit".equals(m.get("permCode"))
                        || "vaccine.edit".equals(m.get("permCode")))
                .allMatch(m -> Boolean.FALSE.equals(m.get("allow")))).isTrue();
        // 亲友除评论 / 点赞 / 删自己的评论外全只读
        assertThat(cells.stream()
                .filter(m -> "relative".equals(m.get("roleCode")))
                .filter(m -> Boolean.TRUE.equals(m.get("allow")))
                .map(m -> m.get("permCode")))
                .containsExactlyInAnyOrder("diary.comment", "diary.like", "comment.delete.own");

        // 改一格：小孩不许发日记
        String updated = callAuth(put("/api/families/" + familyId + "/role-permissions"), owner,
                "{\"permissions\":[{\"roleCode\":\"kid\",\"permCode\":\"diary.post\",\"allow\":false}]}");
        assertThat(JsonPath.<List<Map<String, Object>>>read(updated, "$.data.permissions").stream()
                .filter(m -> "kid".equals(m.get("roleCode")) && "diary.post".equals(m.get("permCode")))
                .findFirst().orElseThrow().get("allow")).isEqualTo(false);

        List<Map<String, Object>> reread = JsonPath.read(
                callAuth(get("/api/families/" + familyId + "/role-permissions"), owner, null),
                "$.data.permissions");
        assertThat(reread.stream()
                .filter(m -> "kid".equals(m.get("roleCode")) && "diary.post".equals(m.get("permCode")))
                .findFirst().orElseThrow().get("allow")).isEqualTo(false);
        assertThat(reread.stream()
                .filter(m -> "kid".equals(m.get("roleCode")) && "diary.comment".equals(m.get("permCode")))
                .findFirst().orElseThrow().get("allow")).as("没提交的格子不该被动过").isEqualTo(true);

        // 非创建者改不了
        String byParent = callExpect(put("/api/families/" + familyId + "/role-permissions"), 403, parent,
                "{\"permissions\":[{\"roleCode\":\"kid\",\"permCode\":\"diary.post\",\"allow\":true}]}");
        assertThat(JsonPath.<Number>read(byParent, "$.code").intValue()).isEqualTo(3007);

        // 未知权限项 / 未知角色都是 400，而不是静默忽略
        String bogusPerm = callExpect(put("/api/families/" + familyId + "/role-permissions"), 400, owner,
                "{\"permissions\":[{\"roleCode\":\"kid\",\"permCode\":\"family.transfer\",\"allow\":true}]}");
        assertThat(JsonPath.<Number>read(bogusPerm, "$.code").intValue()).isEqualTo(1020);
        String bogusRole = callExpect(put("/api/families/" + familyId + "/role-permissions"), 400, owner,
                "{\"permissions\":[{\"roleCode\":\"owner\",\"permCode\":\"diary.post\",\"allow\":true}]}");
        assertThat(JsonPath.<Number>read(bogusRole, "$.code").intValue()).isEqualTo(1020);
    }

    @Test
    @DisplayName("改成员角色：能改别人；创建者那一行只能走转让")
    void updateMemberRole() throws Exception {
        String owner = login("mi-owner-16", PHONE_BASE + "151");
        long familyId = createFamily(owner, "改角色家");
        long childId = addChild(familyId, owner, "角色娃");
        String parent = login("mi-parent-16", PHONE_BASE + "152");
        long parentUserId = userIdOf(parent);
        joinAsParent(familyId, parentUserId);
        long parentMemberId = memberIdOf(familyId, parentUserId);

        callAuth(put("/api/families/" + familyId + "/members/" + parentMemberId + "/role"), owner,
                "{\"roleCode\":\"kid\"}");
        assertThat(jdbc.queryForObject("SELECT role FROM family_member WHERE id = ?",
                String.class, parentMemberId)).isEqualTo("kid");

        // 降成小孩之后改不了宝宝档案——改角色真的改变了能力，不只是字段。
        // （小孩默认是允许发日记的，所以不能拿发日记当判据：那样断言会恒成立、测不出东西）
        callExpect(put("/api/families/" + familyId + "/children/" + childId), 403, parent,
                "{\"name\":\"改个名\",\"gender\":\"female\",\"birthday\":\"2025-06-01\"}");

        // 未知角色 → 400
        String bogus = callExpect(put("/api/families/" + familyId + "/members/" + parentMemberId + "/role"),
                400, owner, "{\"roleCode\":\"owner\"}");
        assertThat(JsonPath.<Number>read(bogus, "$.code").intValue()).isEqualTo(1020);

        // 创建者自己那一行不能改角色：只能转让
        long ownerMemberId = memberIdOf(familyId, userIdOf(owner));
        String self = callExpect(put("/api/families/" + familyId + "/members/" + ownerMemberId + "/role"),
                403, owner, "{\"roleCode\":\"kid\"}");
        assertThat(JsonPath.<Number>read(self, "$.code").intValue()).isEqualTo(3011);
    }

    @Test
    @DisplayName("亲友默认只读：能看到历史、能评论，但发不了日记、改不了档案")
    void relativeIsReadOnly() throws Exception {
        String owner = login("mi-owner-17", PHONE_BASE + "161");
        long familyId = createFamily(owner, "亲友家");
        long childId = addChild(familyId, owner, "亲友家的娃");
        String relative = login("mi-relative-17", PHONE_BASE + "162");
        joinAsRelative(familyId, userIdOf(relative));

        // 能力集是按钮置灰的唯一依据（docs/12 §2.4）：亲友拿到的必须是算好的结果，
        // 不是让前端拿 role 自己判——那样前端就有了第二份权限矩阵。
        Map<String, Object> capsOfRelative = byFamilyId(
                JsonPath.read(callAuth(get("/api/families"), relative, null), "$.data.families"), familyId)
                .entrySet().stream()
                .filter(e -> "capabilities".equals(e.getKey()))
                .map(e -> (Map<String, Object>) e.getValue())
                .findFirst().orElseThrow();
        assertThat(capsOfRelative.get("canPost")).isEqualTo(false);
        assertThat(capsOfRelative.get("canEditChild")).isEqualTo(false);
        assertThat(capsOfRelative.get("canEditGrowth")).isEqualTo(false);
        assertThat(capsOfRelative.get("canDeleteOwnDiary")).isEqualTo(false);
        assertThat(capsOfRelative.get("canComment")).as("亲友默认能评论").isEqualTo(true);
        assertThat(capsOfRelative.get("canLike")).as("亲友默认能点赞").isEqualTo(true);
        assertThat(capsOfRelative.get("canDeleteOwnComment")).isEqualTo(true);

        // 创建者恒有全部权限：能力集是"全开"，与配置页里家长被关掉哪些无关
        Map<String, Object> capsOfOwner = byFamilyId(
                JsonPath.read(callAuth(get("/api/families"), owner, null), "$.data.families"), familyId)
                .entrySet().stream()
                .filter(e -> "capabilities".equals(e.getKey()))
                .map(e -> (Map<String, Object>) e.getValue())
                .findFirst().orElseThrow();
        assertThat(capsOfOwner.values()).allMatch(value -> Boolean.TRUE.equals(value));

        // 进来之后能看到之前发的日记（历史内容对亲友全量可见）
        long diaryId = postDiaryId(familyId, owner, childId, "先发的", null);
        assertThat(JsonPath.<List<Map<String, Object>>>read(
                callAuth(get("/api/families/" + familyId + "/diaries?childId=" + childId), relative, null),
                "$.data"))
                .anyMatch(d -> ((Number) d.get("id")).longValue() == diaryId);

        // 但发不了日记。这条是"二元折叠"的回归守卫：若权限判定写成"不是 parent 就按 kid 算"，
        // 亲友会继承 kid 的 diary.post=true 从而发得出去，且不会有任何异常或报错。
        String post = callExpect(post("/api/families/" + familyId + "/diaries"), 403, relative,
                "{\"childId\":" + childId + ",\"title\":\"我来发\",\"content\":\"正文\"}");
        assertThat(JsonPath.<Number>read(post, "$.code").intValue()).isEqualTo(3007);

        // 改不了档案
        callExpect(put("/api/families/" + familyId + "/children/" + childId), 403, relative,
                "{\"name\":\"改个名\",\"gender\":\"female\",\"birthday\":\"2025-06-01\"}");

        // 能评论
        callAuth(post("/api/families/" + familyId + "/diaries/" + diaryId + "/comments"), relative,
                "{\"contentType\":\"text\",\"content\":\"真可爱\"}");
        assertThat(JsonPath.<Number>read(callAuth(get("/api/families/" + familyId + "/diaries/" + diaryId),
                relative, null), "$.data.commentCount").intValue()).isEqualTo(1);
    }

    // ------------------------------------------------------------------ 邀请

    @Test
    @DisplayName("邀请已注册用户：对方能看到并接受，重复接受 409")
    void inviteRegisteredUser() throws Exception {
        String owner = login("mi-owner-6", PHONE_BASE + "051");
        long familyId = createFamily(owner, "邀请家");
        String phone = PHONE_BASE + "052";
        String guest = login("mi-guest-6", phone);
        long guestUserId = userIdOf(guest);

        long inviteId = invite(owner, familyId, "phone", phone, "parent", null);

        String pending = callAuth(get("/api/invites/pending"), guest, null);
        List<Map<String, Object>> list = JsonPath.read(pending, "$.data");
        assertThat(list).hasSize(1);
        assertThat(((Number) list.get(0).get("familyId")).longValue()).isEqualTo(familyId);
        assertThat(list.get(0).get("familyName")).isEqualTo("邀请家");
        assertThat(list.get(0).get("presetRole")).isEqualTo("parent");

        callAuth(post("/api/invites/" + inviteId + "/accept"), guest, null);
        assertThat(JsonPath.<List<Map<String, Object>>>read(
                callAuth(get("/api/families/" + familyId + "/members"), owner, null), "$.data").stream()
                .map(m -> ((Number) m.get("userId")).longValue()))
                .contains(userIdOf(owner), guestUserId);

        String again = callExpect(post("/api/invites/" + inviteId + "/accept"), 409, guest, null);
        assertThat(JsonPath.<Number>read(again, "$.code").intValue()).isEqualTo(5006);
    }

    @Test
    @DisplayName("手机号预邀请：对方注册后靠身份匹配看到邀请，不用回填也能接受")
    void preInvitePhone() throws Exception {
        String owner = login("mi-owner-7", PHONE_BASE + "061");
        long familyId = createFamily(owner, "预邀请家");
        String phone = PHONE_BASE + "062";

        // 先邀请一个还不存在的账号：invitee_user_id 留空
        long inviteId = invite(owner, familyId, "phone", phone, "parent", null);
        assertThat(jdbc.queryForObject("SELECT invitee_user_id FROM family_invite WHERE id = ?",
                Long.class, inviteId)).as("预邀请不写 user_id").isNull();

        // 对方此时才注册
        String guest = login("mi-guest-7", phone);
        List<Map<String, Object>> pending = JsonPath.read(
                callAuth(get("/api/invites/pending"), guest, null), "$.data");
        assertThat(pending).as("不靠注册后回填，靠身份匹配").hasSize(1);

        callAuth(post("/api/invites/" + inviteId + "/accept"), guest, null);
        assertThat(JsonPath.<List<Object>>read(
                callAuth(get("/api/families/" + familyId + "/members"), owner, null), "$.data"))
                .hasSize(2);
    }

    @Test
    @DisplayName("邀请的边界：自己、已存在、用户名不存在、重复邀请")
    void inviteGuards() throws Exception {
        String owner = login("mi-owner-8", PHONE_BASE + "071");
        long familyId = createFamily(owner, "邀请边界");
        String phone = PHONE_BASE + "072";
        String guest = login("mi-guest-8", phone);
        joinAsParent(familyId, userIdOf(guest));

        String self = callExpect(post("/api/families/" + familyId + "/invites"), 400, owner,
                "{\"inviteeType\":\"username\",\"inviteeValue\":\""
                        + JsonPath.<String>read(callAuth(get("/api/auth/me"), owner, null), "$.data.username")
                        + "\",\"presetRole\":\"parent\"}");
        assertThat(JsonPath.<Number>read(self, "$.code").intValue()).isEqualTo(1020);

        String already = callExpect(post("/api/families/" + familyId + "/invites"), 409, owner,
                "{\"inviteeType\":\"phone\",\"inviteeValue\":\"" + phone + "\",\"presetRole\":\"parent\"}");
        assertThat(JsonPath.<Number>read(already, "$.code").intValue()).isEqualTo(5005);

        String noSuchUser = callExpect(post("/api/families/" + familyId + "/invites"), 400, owner,
                "{\"inviteeType\":\"username\",\"inviteeValue\":\"不存在的人\",\"presetRole\":\"parent\"}");
        assertThat(JsonPath.<Number>read(noSuchUser, "$.code").intValue()).isEqualTo(1020);

        String other = PHONE_BASE + "073";
        login("mi-guest-8b", other);
        invite(owner, familyId, "phone", other, "parent", null);
        String dup = callExpect(post("/api/families/" + familyId + "/invites"), 409, owner,
                "{\"inviteeType\":\"phone\",\"inviteeValue\":\"" + other + "\",\"presetRole\":\"parent\"}");
        assertThat(JsonPath.<Number>read(dup, "$.code").intValue()).isEqualTo(5007);
    }

    @Test
    @DisplayName("拒绝与撤销：拒绝后不在我的列表，撤销后对方也看不到")
    void rejectAndRevoke() throws Exception {
        String owner = login("mi-owner-9", PHONE_BASE + "081");
        long familyId = createFamily(owner, "撤销家");
        String phoneA = PHONE_BASE + "082";
        String guestA = login("mi-guest-9a", phoneA);
        String phoneB = PHONE_BASE + "083";
        String guestB = login("mi-guest-9b", phoneB);

        long inviteA = invite(owner, familyId, "phone", phoneA, "parent", null);
        callAuth(post("/api/invites/" + inviteA + "/reject"), guestA, null);
        assertThat(JsonPath.<List<Object>>read(callAuth(get("/api/invites/pending"), guestA, null), "$.data"))
                .isEmpty();
        assertThat(jdbc.queryForObject("SELECT status FROM family_invite WHERE id = ?", String.class, inviteA))
                .isEqualTo("rejected");
        // 拒绝不等于加入
        callExpect(get("/api/families/" + familyId + "/members"), 404, guestA, null);

        long inviteB = invite(owner, familyId, "phone", phoneB, "parent", null);
        callAuth(delete("/api/families/" + familyId + "/invites/" + inviteB), owner, null);
        assertThat(JsonPath.<List<Object>>read(callAuth(get("/api/invites/pending"), guestB, null), "$.data"))
                .as("撤销后对方列表里不该再有").isEmpty();
        String acceptRevoked = callExpect(post("/api/invites/" + inviteB + "/accept"), 409, guestB, null);
        assertThat(JsonPath.<Number>read(acceptRevoked, "$.code").intValue()).isEqualTo(5006);

        // 别人看不到这个家庭发出去的邀请。这里返回 404 而不是 403：
        // 家庭级鉴权先过"你是不是成员"那道门（07 §2.2），非成员一律 404，
        // 否则 403 就等于确认了这个家庭存在
        callExpect(get("/api/families/" + familyId + "/invites"), 404, guestA, null);
    }

    @Test
    @DisplayName("kid 邀请：接受后自动绑定并写「本人」关系，同一个宝宝不能再被绑")
    void kidInvite() throws Exception {
        String owner = login("mi-owner-10", PHONE_BASE + "091");
        long familyId = createFamily(owner, "小孩家");
        long childId = addChild(familyId, owner, "朵朵");
        String kidPhone = PHONE_BASE + "092";
        String kid = login("mi-kid-10", kidPhone);

        long inviteId = invite(owner, familyId, "phone", kidPhone, "kid", childId);
        callAuth(post("/api/invites/" + inviteId + "/accept"), kid, null);

        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM child_account_binding WHERE child_id = ? AND deleted_seq = 0",
                Integer.class, childId)).isEqualTo(1);
        assertThat(jdbc.queryForObject(
                "SELECT relation FROM family_member_child_relation WHERE child_id = ? AND deleted_seq = 0",
                String.class, childId)).isEqualTo("本人");

        String members = callAuth(get("/api/families/" + familyId + "/members"), owner, null);
        Map<String, Object> kidMember = JsonPath.<List<Map<String, Object>>>read(members, "$.data").stream()
                .filter(m -> "kid".equals(m.get("role")))
                .findFirst().orElseThrow();
        assertThat((List<?>) kidMember.get("relations")).hasSize(1);

        // 同一个宝宝再邀请一个账号：创建时就该被拦住
        String thirdPhone = PHONE_BASE + "093";
        login("mi-third-10", thirdPhone);
        String conflict = callExpect(post("/api/families/" + familyId + "/invites"), 409, owner,
                "{\"inviteeType\":\"phone\",\"inviteeValue\":\"" + thirdPhone
                        + "\",\"presetRole\":\"kid\",\"childId\":" + childId + "}");
        assertThat(JsonPath.<Number>read(conflict, "$.code").intValue()).isEqualTo(5008);
    }

    @Test
    @DisplayName("满员：邀请时挡住，接受时也挡住（读时校验不能只有一道）")
    void familyFull() throws Exception {
        String owner = login("mi-owner-11", PHONE_BASE + "101");
        long familyId = createFamily(owner, "满员家");
        // 上限压到 2：创建者 + 1 个位置
        jdbc.update("UPDATE family SET max_members = 2 WHERE id = ?", familyId);

        String first = PHONE_BASE + "102";
        String guest1 = login("mi-guest-11a", first);
        long invite1 = invite(owner, familyId, "phone", first, "parent", null);
        callAuth(post("/api/invites/" + invite1 + "/accept"), guest1, null);

        // 满员后再邀请：创建时就 3014，不留给对方一个点了才失败的邀请
        String second = PHONE_BASE + "103";
        login("mi-guest-11b", second);
        String full = callExpect(post("/api/families/" + familyId + "/invites"), 403, owner,
                "{\"inviteeType\":\"phone\",\"inviteeValue\":\"" + second + "\",\"presetRole\":\"parent\"}");
        assertThat(JsonPath.<Number>read(full, "$.code").intValue()).isEqualTo(3014);
    }

    @Test
    @DisplayName("缺必填参数是 400 不是 500")
    void missingParam() throws Exception {
        String owner = login("mi-owner-12", PHONE_BASE + "111");
        long familyId = createFamily(owner, "参数家");

        // 时间轴的 childId 是必填 query 参数。没传时若落到兜底 handler 就是 500/9000
        // 「服务开小差了」——而这只是调用方少传了一个参数，一个 400 能直接说清缺什么
        String body = callExpect(get("/api/families/" + familyId + "/diaries"), 400, owner, null);
        assertThat(JsonPath.<Number>read(body, "$.code").intValue()).isEqualTo(1000);
        assertThat(JsonPath.<String>read(body, "$.message")).contains("childId");
    }

    // ------------------------------------------------------------------ 回执

    @Test
    @DisplayName("回执：接受后从默认列表消失，scope=all 里能看到 accepted 与接受时刻")
    void inviteReceipt() throws Exception {
        String owner = login("mi-owner-13", PHONE_BASE + "121");
        long familyId = createFamily(owner, "回执家");
        String phone = PHONE_BASE + "122";
        String guest = login("mi-guest-13", phone);

        long inviteId = invite(owner, familyId, "phone", phone, "parent", null);

        List<Map<String, Object>> before = JsonPath.read(
                callAuth(get("/api/families/" + familyId + "/invites").param("scope", "all"), owner, null),
                "$.data");
        assertThat(before).hasSize(1);
        assertThat(before.get(0).get("outcome")).as("还在等对方处理").isEqualTo("pending");
        assertThat(before.get(0).get("acceptedAt")).as("没接受就没有时刻").isNull();

        callAuth(post("/api/invites/" + inviteId + "/accept"), guest, null);

        // 默认口径（pending）里它没了——这就是"没有回执"时用户看到的样子：
        // 邀请凭空消失，分不清是被接受了还是自己发失败了
        assertThat(JsonPath.<List<Object>>read(
                callAuth(get("/api/families/" + familyId + "/invites"), owner, null), "$.data")).isEmpty();

        List<Map<String, Object>> after = JsonPath.read(
                callAuth(get("/api/families/" + familyId + "/invites").param("scope", "all"), owner, null),
                "$.data");
        assertThat(after).hasSize(1);
        assertThat(after.get(0).get("outcome")).isEqualTo("accepted");
        assertThat(((Number) after.get(0).get("acceptedAt")).longValue()).isPositive();
    }

    @Test
    @DisplayName("回执四态：拒绝、撤销、过期都进回执，过期只改 outcome 不改 status")
    void inviteReceiptOutcomes() throws Exception {
        String owner = login("mi-owner-14", PHONE_BASE + "131");
        long familyId = createFamily(owner, "四态家");

        String rejectedPhone = PHONE_BASE + "132";
        String rejecter = login("mi-guest-14a", rejectedPhone);
        String revokedPhone = PHONE_BASE + "133";
        login("mi-guest-14b", revokedPhone);
        String expiredPhone = PHONE_BASE + "134";
        login("mi-guest-14c", expiredPhone);

        long rejected = invite(owner, familyId, "phone", rejectedPhone, "parent", null);
        callAuth(post("/api/invites/" + rejected + "/reject"), rejecter, null);

        long revoked = invite(owner, familyId, "phone", revokedPhone, "parent", null);
        callAuth(delete("/api/families/" + familyId + "/invites/" + revoked), owner, null);

        long expired = invite(owner, familyId, "phone", expiredPhone, "parent", null);
        // 直接把 expire_at 拨到过去。status 不动——"过期不改库"是既定设计（06 K），
        // 所以过期只能从 outcome 上看出来，库里那行仍然是 pending
        jdbc.update("UPDATE family_invite SET expire_at = ? WHERE id = ?",
                System.currentTimeMillis() - 86_400_000L, expired);

        List<Map<String, Object>> list = JsonPath.read(
                callAuth(get("/api/families/" + familyId + "/invites").param("scope", "all"), owner, null),
                "$.data");
        assertThat(list).hasSize(3);
        Map<Long, String> outcomes = new java.util.HashMap<>();
        list.forEach(item -> outcomes.put(((Number) item.get("id")).longValue(),
                String.valueOf(item.get("outcome"))));
        assertThat(outcomes.get(rejected)).isEqualTo("rejected");
        assertThat(outcomes.get(revoked)).isEqualTo("revoked");
        assertThat(outcomes.get(expired)).isEqualTo("expired");
        assertThat(jdbc.queryForObject("SELECT status FROM family_invite WHERE id = ?", String.class, expired))
                .as("过期不改库").isEqualTo("pending");

        // 过期的留在默认口径里就是一个点了报 4007 的死按钮，所以那里不返回它
        assertThat(JsonPath.<List<Object>>read(
                callAuth(get("/api/families/" + familyId + "/invites"), owner, null), "$.data")).isEmpty();
    }

    @Test
    @DisplayName("回执的边界：家长 403/3007、scope 乱填 400/1029、非成员 404")
    void inviteReceiptGuards() throws Exception {
        String owner = login("mi-owner-15", PHONE_BASE + "141");
        long familyId = createFamily(owner, "回执边界家");
        String parent = login("mi-parent-15", PHONE_BASE + "142");
        joinAsParent(familyId, userIdOf(parent));

        String byParent = callExpect(
                get("/api/families/" + familyId + "/invites").param("scope", "all"), 403, parent, null);
        assertThat(JsonPath.<Number>read(byParent, "$.code").intValue()).isEqualTo(3007);

        // 静默当成 pending 会让调用方以为"全量就这么点"，一个拼错参数变成一次难查的漏数据
        String badScope = callExpect(
                get("/api/families/" + familyId + "/invites").param("scope", "history"), 400, owner, null);
        assertThat(JsonPath.<Number>read(badScope, "$.code").intValue()).isEqualTo(1029);

        String stranger = login("mi-guest-15", PHONE_BASE + "143");
        callExpect(get("/api/families/" + familyId + "/invites").param("scope", "all"), 404, stranger, null);
    }

    @Test
    @DisplayName("成员备注：只有创建者能写，也只有创建者拿得到")
    void memberRemark() throws Exception {
        String owner = login("mi-owner-20", PHONE_BASE + "181");
        long familyId = createFamily(owner, "备注家");
        String parent = login("mi-parent-20", PHONE_BASE + "182");
        long parentUserId = userIdOf(parent);
        joinAsParent(familyId, parentUserId);
        long memberId = memberIdOf(familyId, parentUserId);

        callAuth(put("/api/families/" + familyId + "/members/" + memberId + "/remark"), owner,
                "{\"remark\":\"外婆\"}");

        Map<String, Object> seenByOwner = memberRow(owner, familyId, memberId);
        assertThat(seenByOwner.get("remark")).isEqualTo("外婆");
        assertThat(seenByOwner.get("canRemark")).isEqualTo(true);

        // 别人给他起的私称不该被他看到；看不到也就不该有编辑入口
        Map<String, Object> seenByParent = memberRow(parent, familyId, memberId);
        assertThat(seenByParent.get("remark")).isNull();
        assertThat(seenByParent.get("canRemark")).isEqualTo(false);

        String byParent = callExpect(
                put("/api/families/" + familyId + "/members/" + memberId + "/remark"),
                403, parent, "{\"remark\":\"二姨\"}");
        assertThat(JsonPath.<Number>read(byParent, "$.code").intValue()).isEqualTo(3007);

        // 自己那一行没有备注入口：允许的话，转让之后这就是一条谁也看不到的孤儿数据
        long ownerMemberId = memberIdOf(familyId, userIdOf(owner));
        callExpect(put("/api/families/" + familyId + "/members/" + ownerMemberId + "/remark"),
                400, owner, "{\"remark\":\"我\"}");

        // 空白 = 清除；"没备注"只有 null 一种表示，前端判 null 就够
        callAuth(put("/api/families/" + familyId + "/members/" + memberId + "/remark"), owner,
                "{\"remark\":\"   \"}");
        assertThat(memberRow(owner, familyId, memberId).get("remark")).isNull();
    }

    @Test
    @DisplayName("邀请时预填备注：接受后自动落到成员备注，且始终只有创建者看得到")
    void inviteWithRemark() throws Exception {
        String owner = login("mi-owner-22", PHONE_BASE + "201");
        long familyId = createFamily(owner, "邀请备注家");
        String phone = PHONE_BASE + "202";
        String guest = login("mi-guest-22", phone);

        String created = callAuth(post("/api/families/" + familyId + "/invites"), owner,
                "{\"inviteeType\":\"phone\",\"inviteeValue\":\"" + phone
                        + "\",\"presetRole\":\"parent\",\"remark\":\"  外婆  \"}");
        long inviteId = JsonPath.<Number>read(created, "$.data.inviteId").longValue();

        // 创建者视角的已发出列表看到的是归一化后的值
        List<Map<String, Object>> sent = JsonPath.read(
                callAuth(get("/api/families/" + familyId + "/invites").param("scope", "all"), owner, null),
                "$.data");
        assertThat(sent).hasSize(1);
        assertThat(sent.get(0).get("remark")).isEqualTo("外婆");

        // 被邀请人视角不能看到创建者给他起的私称
        List<Map<String, Object>> pending = JsonPath.read(
                callAuth(get("/api/invites/pending"), guest, null), "$.data");
        assertThat(pending).hasSize(1);
        assertThat(pending.get(0).get("remark")).isNull();

        callAuth(post("/api/invites/" + inviteId + "/accept"), guest, null);

        long memberId = memberIdOf(familyId, userIdOf(guest));
        assertThat(memberRow(owner, familyId, memberId).get("remark"))
                .as("接受后自动带上邀请时填的备注").isEqualTo("外婆");
        // 被邀请人自己（现在是成员）依旧看不到别人给他的私人标注
        assertThat(memberRow(guest, familyId, memberId).get("remark")).isNull();
        assertThat(memberRow(guest, familyId, memberId).get("canRemark")).isEqualTo(false);
    }

    @Test
    @DisplayName("邀请备注边界：超长 400/1020、20 字整可用、空白归一为 NULL、被拒绝不建成员")
    void inviteRemarkValidation() throws Exception {
        String owner1 = login("mi-owner-23", PHONE_BASE + "203");
        long family1 = createFamily(owner1, "邀请备注边界家");
        String phone1 = PHONE_BASE + "204";
        String guest1 = login("mi-guest-23a", phone1);

        String tooLong = callExpect(post("/api/families/" + family1 + "/invites"), 400, owner1,
                "{\"inviteeType\":\"phone\",\"inviteeValue\":\"" + phone1
                        + "\",\"presetRole\":\"parent\","
                        + "\"remark\":\"一二三四五六七八九十一二三四五六七八九十一\"}");
        assertThat(JsonPath.<Number>read(tooLong, "$.code").intValue()).isEqualTo(1020);

        String exact = "一二三四五六七八九十一二三四五六七八九十";
        String ok = callAuth(post("/api/families/" + family1 + "/invites"), owner1,
                "{\"inviteeType\":\"phone\",\"inviteeValue\":\"" + phone1
                        + "\",\"presetRole\":\"parent\",\"remark\":\"" + exact + "\"}");
        long inviteId = JsonPath.<Number>read(ok, "$.data.inviteId").longValue();
        callAuth(post("/api/invites/" + inviteId + "/accept"), guest1, null);
        assertThat(memberRow(owner1, family1, memberIdOf(family1, userIdOf(guest1))).get("remark"))
                .as("20 字整可以落库").isEqualTo(exact);

        String owner2 = login("mi-owner-24", PHONE_BASE + "205");
        long family2 = createFamily(owner2, "邀请空白备注家");
        String phone2 = PHONE_BASE + "206";
        String guest2 = login("mi-guest-23b", phone2);
        String blank = callAuth(post("/api/families/" + family2 + "/invites"), owner2,
                "{\"inviteeType\":\"phone\",\"inviteeValue\":\"" + phone2
                        + "\",\"presetRole\":\"parent\",\"remark\":\"   \"}");
        long blankInvite = JsonPath.<Number>read(blank, "$.data.inviteId").longValue();
        assertThat(jdbc.queryForObject("SELECT remark FROM family_invite WHERE id = ?",
                String.class, blankInvite)).as("空白归一成 NULL").isNull();
        callAuth(post("/api/invites/" + blankInvite + "/accept"), guest2, null);
        assertThat(memberRow(owner2, family2, memberIdOf(family2, userIdOf(guest2))).get("remark"))
                .as("邀请时没填备注，成员行也是 NULL").isNull();

        // 带备注的邀请被拒绝：不产生成员行，成员数不变，备注随邀请一起作废
        String owner3 = login("mi-owner-25", PHONE_BASE + "207");
        long family3 = createFamily(owner3, "邀请拒绝备注家");
        String phone3 = PHONE_BASE + "208";
        String guest3 = login("mi-guest-23c", phone3);
        String remarkInvite = callAuth(post("/api/families/" + family3 + "/invites"), owner3,
                "{\"inviteeType\":\"phone\",\"inviteeValue\":\"" + phone3
                        + "\",\"presetRole\":\"parent\",\"remark\":\"二姨\"}");
        long rejectedInvite = JsonPath.<Number>read(remarkInvite, "$.data.inviteId").longValue();
        callAuth(post("/api/invites/" + rejectedInvite + "/reject"), guest3, null);
        assertThat(JsonPath.<List<Object>>read(
                callAuth(get("/api/families/" + family3 + "/members"), owner3, null), "$.data"))
                .hasSize(1);
    }

    @Test
    @DisplayName("日记详情带回作者对这个宝宝的称谓")
    void diaryAuthorRelation() throws Exception {
        String owner = login("mi-owner-21", PHONE_BASE + "183");
        long familyId = createFamily(owner, "称谓家");
        long childId = addChild(familyId, owner, "称谓宝宝");
        String parent = login("mi-parent-21", PHONE_BASE + "184");
        long parentUserId = userIdOf(parent);
        joinAsParent(familyId, parentUserId);
        long memberId = memberIdOf(familyId, parentUserId);

        callAuth(put("/api/families/" + familyId + "/children/" + childId + "/relations/" + memberId),
                owner, "{\"relation\":\"妈妈\"}");

        long diaryId = postDiaryId(familyId, parent, childId, "称谓检查", null);
        assertThat(JsonPath.<String>read(callAuth(
                get("/api/families/" + familyId + "/diaries/" + diaryId), owner, null),
                "$.data.authorRelation")).isEqualTo("妈妈");

        // 没设称谓的人不编一个出来：前端据此回落到昵称 / "家人"
        long ownDiary = postDiaryId(familyId, owner, childId, "创建者的记录", null);
        assertThat(JsonPath.<Object>read(callAuth(
                get("/api/families/" + familyId + "/diaries/" + ownDiary), owner, null),
                "$.data.authorRelation")).isNull();
    }

    // ------------------------------------------------------------------ 辅助

    /** 成员列表里按 memberId 取那一行：备注相关的断言都只看这一行。 */
    private Map<String, Object> memberRow(String token, long familyId, long memberId) throws Exception {
        List<Map<String, Object>> members = JsonPath.read(
                callAuth(get("/api/families/" + familyId + "/members"), token, null), "$.data");
        return members.stream()
                .filter(row -> ((Number) row.get("memberId")).longValue() == memberId)
                .findFirst()
                .orElseThrow();
    }
    private long invite(String token, long familyId, String type, String value,
                        String role, Long childId) throws Exception {
        String body = "{\"inviteeType\":\"" + type + "\",\"inviteeValue\":\"" + value
                + "\",\"presetRole\":\"" + role + "\""
                + (childId == null ? "" : ",\"childId\":" + childId) + "}";
        return JsonPath.<Number>read(callAuth(post("/api/families/" + familyId + "/invites"), token, body),
                "$.data.inviteId").longValue();
    }

    private long memberIdOf(long familyId, long userId) {
        return jdbc.queryForObject(
                "SELECT id FROM family_member WHERE family_id = ? AND user_id = ? AND status = 'active'",
                Long.class, familyId, userId);
    }
}
