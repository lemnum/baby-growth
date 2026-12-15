package io.github.lemnum.growth.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.github.lemnum.growth.application.family.FamilyPurger;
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
 * 转让创建者 + 家庭三段式删除。
 *
 * <p>号码段 {@code 13320000xxx}（见 {@link E2eSupport#login}）。
 *
 * <p>冷静期是 7 天，测试不能真等。两种造法都只用"改那一列"，不改时钟——
 * 到期判定读的就是 {@code purge_available_at}（同 {@code RecycleBinE2ETest} 的理由）：
 * <ul>
 *   <li><b>未到期</b>：什么都不改，申请完立刻确认，应当 403/3013</li>
 *   <li><b>已到期</b>：把 {@code purge_available_at} 推到过去，等价于等了 7 天</li>
 * </ul>
 *
 * <p>后台遍历不靠 {@code @Scheduled}（测试里关掉了）：用例自己 {@code @Autowired} 调
 * {@link FamilyPurger#purge()}，否则清理会在用例之间随机跑，表现为"上一个用例过、下一个 500"。
 */
class FamilyDeletionE2ETest extends E2eSupport {

    private static final String PHONE_BASE = "13320000";
    private static final long DAY = 24L * 60 * 60 * 1000;

    @Autowired
    private FamilyPurger purger;

    // ------------------------------------------------------------------ 转让创建者

    @Test
    @DisplayName("转让：角色互换、owner_member_id 回填，原创建者随即失去管理权")
    void transferOwnership() throws Exception {
        String owner = login("fd-owner-1", PHONE_BASE + "001");
        long familyId = createFamily(owner, "转让家");
        String parent = login("fd-parent-1", PHONE_BASE + "002");
        long parentUserId = userIdOf(parent);
        joinAsParent(familyId, parentUserId);
        long targetMemberId = memberIdOf(familyId, parentUserId);

        callAuth(post("/api/families/" + familyId + "/transfer"), owner,
                "{\"targetMemberId\":" + targetMemberId + "}");

        // 两边都是 parent：转让只改 owner_member_id，不在 role 上做文章。
        // 若这里期望"新 owner 的 role 变成 owner"，就等于把身份又写回 role 了。
        assertThat(roleOf(familyId, userIdOf(owner))).isEqualTo("parent");
        assertThat(roleOf(familyId, parentUserId)).isEqualTo("parent");
        assertThat(jdbc.queryForObject("SELECT owner_member_id FROM family WHERE id = ?",
                Long.class, familyId)).isEqualTo(targetMemberId);

        // 新 owner 能管人，原 owner 不能了 —— 而不只是"角色字段变了"
        List<Map<String, Object>> asNewOwner = JsonPath.read(
                callAuth(get("/api/families/" + familyId + "/members"), parent, null), "$.data");
        assertThat(asNewOwner.get(0).get("isOwner")).as("创建者排在最前").isEqualTo(true);
        assertThat(asNewOwner.get(0).get("role")).as("创建者的权限档位是家长").isEqualTo("parent");
        String oldOwnerTries = callExpect(post("/api/families/" + familyId + "/transfer"), 403,
                owner, "{\"targetMemberId\":" + targetMemberId + "}");
        assertThat(JsonPath.<Number>read(oldOwnerTries, "$.code").intValue()).isEqualTo(3007);

        // 家庭仍在"我的家庭"里，只是角色换了
        List<Map<String, Object>> families = JsonPath.read(
                callAuth(get("/api/families"), owner, null), "$.data.families");
        assertThat(byFamilyId(families, familyId).get("role")).isEqualTo("parent");
    }

    @Test
    @DisplayName("转让的边界：转给小孩、转给自己、目标不存在、非创建者发起")
    void transferGuards() throws Exception {
        String owner = login("fd-owner-2", PHONE_BASE + "011");
        long familyId = createFamily(owner, "转让边界");
        long ownerUserId = userIdOf(owner);

        // 小孩：直接造一条 kid 成员行（kid 邀请要求先有宝宝档案，这里测的是转让本身）
        String kid = login("fd-kid-2", PHONE_BASE + "012");
        long kidUserId = userIdOf(kid);
        jdbc.update("INSERT INTO family_member(family_id, user_id, role, status, joined_at, deleted_seq) "
                + "VALUES (?, ?, 'kid', 'active', ?, 0)", familyId, kidUserId, System.currentTimeMillis());
        String toKid = callExpect(post("/api/families/" + familyId + "/transfer"), 403, owner,
                "{\"targetMemberId\":" + memberIdOf(familyId, kidUserId) + "}");
        assertThat(JsonPath.<Number>read(toKid, "$.code").intValue()).isEqualTo(3011);

        String toSelf = callExpect(post("/api/families/" + familyId + "/transfer"), 400, owner,
                "{\"targetMemberId\":" + memberIdOf(familyId, ownerUserId) + "}");
        assertThat(JsonPath.<Number>read(toSelf, "$.code").intValue()).isEqualTo(1023);

        String missing = callExpect(post("/api/families/" + familyId + "/transfer"), 404, owner,
                "{\"targetMemberId\":99999999}");
        assertThat(JsonPath.<Number>read(missing, "$.code").intValue()).isEqualTo(4008);

        String parent = login("fd-parent-2", PHONE_BASE + "013");
        joinAsParent(familyId, userIdOf(parent));
        String byParent = callExpect(post("/api/families/" + familyId + "/transfer"), 403, parent,
                "{\"targetMemberId\":" + memberIdOf(familyId, ownerUserId) + "}");
        assertThat(JsonPath.<Number>read(byParent, "$.code").intValue()).isEqualTo(3007);
    }

    // ------------------------------------------------------------------ 申请删除

    @Test
    @DisplayName("申请删除：名称不符 1022，正确后进入 frozen，成员仍可见但写不了")
    void requestDelete() throws Exception {
        String owner = login("fd-owner-3", PHONE_BASE + "021");
        long familyId = createFamily(owner, "待删的家");
        long childId = addChild(familyId, owner, "朵朵");
        String parent = login("fd-parent-3", PHONE_BASE + "022");
        joinAsParent(familyId, userIdOf(parent));

        String wrongName = callExpect(post("/api/families/" + familyId + "/delete-request"), 400, owner,
                "{\"confirmName\":\"错的名字\"}");
        assertThat(JsonPath.<Number>read(wrongName, "$.code").intValue()).isEqualTo(1022);
        assertThat(JsonPath.<String>read(wrongName, "$.message")).contains("待删的家");
        assertThat(familyStatus(familyId)).as("名称不符不该改状态").isEqualTo("active");

        String body = callAuth(post("/api/families/" + familyId + "/delete-request"), owner,
                "{\"confirmName\":\"待删的家\"}");
        assertThat(JsonPath.<String>read(body, "$.data.status")).isEqualTo("frozen");
        assertThat(JsonPath.<Boolean>read(body, "$.data.canCancel")).isTrue();
        assertThat(JsonPath.<Boolean>read(body, "$.data.canConfirm")).as("刚申请不能确认").isFalse();
        assertThat(JsonPath.<Number>read(body, "$.data.remainingSeconds").intValue())
                .isBetween(6 * 24 * 3600, 7 * 24 * 3600);

        // 冷静期的核心：成员仍然看得见（否则"7 天后才删"就没有意义）
        List<Map<String, Object>> families = JsonPath.read(
                callAuth(get("/api/families"), parent, null), "$.data.families");
        Map<String, Object> seen = byFamilyId(families, familyId);
        assertThat(seen.get("status")).isEqualTo("frozen");
        assertThat(seen.get("writable")).isEqualTo(false);
        assertThat(childrenOf(seen)).hasSize(1);

        // 但写操作一律 3012：发日记、加宝宝、改开关全拦
        String postDenied = callExpect(post("/api/families/" + familyId + "/diaries"), 403, owner,
                "{\"childId\":" + childId + ",\"title\":\"还想发\"}");
        assertThat(JsonPath.<Number>read(postDenied, "$.code").intValue()).isEqualTo(3012);
        String childDenied = callExpect(post("/api/families/" + familyId + "/children"), 403, owner,
                "{\"name\":\"二宝\",\"gender\":\"male\",\"birthday\":\"2025-01-01\"}");
        assertThat(JsonPath.<Number>read(childDenied, "$.code").intValue()).isEqualTo(3012);

        // 唯一例外：成员可以退出（退出是账号权利，不该被锁 7 天）
        callAuth(post("/api/families/" + familyId + "/leave"), parent, null);

        // 重复申请不该刷新冷静期，否则"再点一次"= "延长 7 天"，永远删不掉
        Long frozenAt = jdbc.queryForObject("SELECT purge_available_at FROM family WHERE id = ?",
                Long.class, familyId);
        String again = callExpect(post("/api/families/" + familyId + "/delete-request"), 409, owner,
                "{\"confirmName\":\"待删的家\"}");
        assertThat(JsonPath.<Number>read(again, "$.code").intValue()).isEqualTo(5009);
        assertThat(jdbc.queryForObject("SELECT purge_available_at FROM family WHERE id = ?",
                Long.class, familyId)).isEqualTo(frozenAt);
    }

    @Test
    @DisplayName("申请删除会撤销 pending 邀请：冷静期里不该还能有人接受进来")
    void requestDeleteRevokesInvites() throws Exception {
        String owner = login("fd-owner-4", PHONE_BASE + "031");
        long familyId = createFamily(owner, "撤邀请家");
        addChild(familyId, owner, "朵朵");
        String phone = PHONE_BASE + "032";
        String guest = login("fd-guest-4", phone);
        long inviteId = invite(owner, familyId, phone);

        callAuth(post("/api/families/" + familyId + "/delete-request"), owner,
                "{\"confirmName\":\"撤邀请家\"}");

        assertThat(jdbc.queryForObject("SELECT status FROM family_invite WHERE id = ?",
                String.class, inviteId)).isEqualTo("revoked");
        assertThat(JsonPath.<List<Object>>read(callAuth(get("/api/invites/pending"), guest, null), "$.data"))
                .isEmpty();
        // 接受了也进不来：邀请已 revoked，落到"已被处理"的 CAS 失败（409/5006），
        // 而不是让人进一个已申请删除的家庭
        String acceptRevoked = callExpect(post("/api/invites/" + inviteId + "/accept"), 409, guest, null);
        assertThat(JsonPath.<Number>read(acceptRevoked, "$.code").intValue()).isEqualTo(5006);
    }

    // ------------------------------------------------------------------ 冷静期与撤销

    @Test
    @DisplayName("冷静期未满：确认 403/3013 且 message 带剩余秒数，状态仍是 frozen")
    void confirmBeforeDue() throws Exception {
        String owner = login("fd-owner-5", PHONE_BASE + "041");
        long familyId = createFamily(owner, "没到期");
        addChild(familyId, owner, "朵朵");
        callAuth(post("/api/families/" + familyId + "/delete-request"), owner,
                "{\"confirmName\":\"没到期\"}");

        String body = callExpect(post("/api/families/" + familyId + "/delete-confirm"), 403, owner, null);
        assertThat(JsonPath.<Number>read(body, "$.code").intValue()).isEqualTo(3013);
        assertThat(JsonPath.<String>read(body, "$.message")).contains("冷静期还剩");
        assertThat(familyStatus(familyId)).as("没到期不许动状态").isEqualTo("frozen");
        assertThat(activeMembers(familyId)).as("成员也不许动").isEqualTo(1);
    }

    @Test
    @DisplayName("撤销：恢复 active 且清空两个时刻，写操作随之恢复")
    void cancelDelete() throws Exception {
        String owner = login("fd-owner-6", PHONE_BASE + "051");
        long familyId = createFamily(owner, "撤销家");
        addChild(familyId, owner, "朵朵");
        callAuth(post("/api/families/" + familyId + "/delete-request"), owner,
                "{\"confirmName\":\"撤销家\"}");

        String body = callAuth(post("/api/families/" + familyId + "/delete-cancel"), owner, null);
        assertThat(JsonPath.<String>read(body, "$.data.status")).isEqualTo("active");
        assertThat(familyStatus(familyId)).isEqualTo("active");
        // 三个字段一起清：留着 freeze_by 会让"谁申请过删除"在撤销后依然可见
        Map<String, Object> row = jdbc.queryForMap(
                "SELECT freeze_at, freeze_by, purge_available_at FROM family WHERE id = ?", familyId);
        assertThat(row.get("freeze_at")).isNull();
        assertThat(row.get("freeze_by")).isNull();
        assertThat(row.get("purge_available_at")).isNull();

        // 写操作恢复：加宝宝成功
        addChild(familyId, owner, "二宝");

        // 重复撤销：已不是 frozen
        String again = callExpect(post("/api/families/" + familyId + "/delete-cancel"), 409, owner, null);
        assertThat(JsonPath.<Number>read(again, "$.code").intValue()).isEqualTo(5009);

        // 从没申请过就撤销：同样是 5009，不静默成功（换个人，普通账号的家庭配额只有 1）
        String other = login("fd-owner-6b", PHONE_BASE + "052");
        long fresh = createFamily(other, "撤销家二号");
        assertThat(JsonPath.<Number>read(
                callExpect(post("/api/families/" + fresh + "/delete-cancel"), 409, other, null), "$.code")
                .intValue()).isEqualTo(5009);
    }

    @Test
    @DisplayName("冷静期里禁止转让：想转让就先撤销删除")
    void transferBlockedWhileFrozen() throws Exception {
        String owner = login("fd-owner-7", PHONE_BASE + "061");
        long familyId = createFamily(owner, "冻结转让");
        addChild(familyId, owner, "朵朵");
        String parent = login("fd-parent-7", PHONE_BASE + "062");
        long parentUserId = userIdOf(parent);
        joinAsParent(familyId, parentUserId);
        callAuth(post("/api/families/" + familyId + "/delete-request"), owner,
                "{\"confirmName\":\"冻结转让\"}");

        String body = callExpect(post("/api/families/" + familyId + "/transfer"), 403, owner,
                "{\"targetMemberId\":" + memberIdOf(familyId, parentUserId) + "}");
        assertThat(JsonPath.<Number>read(body, "$.code").intValue()).isEqualTo(3012);
    }

    // ------------------------------------------------------------------ 二次确认

    @Test
    @DisplayName("到期后确认：成员全被移出（含创建者），所有人访问都是 404")
    void confirmAfterDue() throws Exception {
        String owner = login("fd-owner-8", PHONE_BASE + "071");
        long familyId = createFamily(owner, "要没了");
        long childId = addChild(familyId, owner, "朵朵");
        String parent = login("fd-parent-8", PHONE_BASE + "072");
        joinAsParent(familyId, userIdOf(parent));
        callAuth(post("/api/families/" + familyId + "/delete-request"), owner,
                "{\"confirmName\":\"要没了\"}");
        expireCoolDown(familyId);

        String body = callAuth(post("/api/families/" + familyId + "/delete-confirm"), owner, null);
        assertThat(JsonPath.<String>read(body, "$.data.status")).isEqualTo("purging");

        assertThat(familyStatus(familyId)).isEqualTo("purging");
        assertThat(jdbc.queryForObject("SELECT member_count FROM family WHERE id = ?", Integer.class, familyId))
                .isZero();
        assertThat(activeMembers(familyId)).isZero();
        // exit_reason 分得清"自己退的/被踢的/家庭没了"
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM family_member "
                + "WHERE family_id = ? AND exit_reason = 'family_purged'", Integer.class, familyId))
                .isEqualTo(2);

        // 「所有人都看不到」：创建者自己也被移出，这就是"管理者再退出家庭"
        callExpect(get("/api/families/" + familyId + "/members"), 404, owner, null);
        callExpect(get("/api/families/" + familyId + "/members"), 404, parent, null);
        callExpect(post("/api/families/" + familyId + "/diaries"), 404, owner,
                "{\"childId\":" + childId + ",\"title\":\"晚了\"}");
        // 我的家庭列表里也不该再有它
        assertThat(JsonPath.<List<Map<String, Object>>>read(
                callAuth(get("/api/families"), owner, null), "$.data.families"))
                .noneMatch(f -> ((Number) f.get("familyId")).longValue() == familyId);

        // 重复确认幂等：purging 已经不是成员了，所以是 404 而不是 500 —— 前端拿到 404 说明
        // "这个家庭已经不在你名下"，比"再确认一次"更准确
        callExpect(post("/api/families/" + familyId + "/delete-confirm"), 404, owner, null);
        // 撤销也来不及了
        callExpect(post("/api/families/" + familyId + "/delete-cancel"), 404, owner, null);
    }

    @Test
    @DisplayName("空家庭跳过冷静期：申请完立刻可确认，remainingSeconds 为 0")
    void emptyFamilySkipsCoolDown() throws Exception {
        String owner = login("fd-owner-9", PHONE_BASE + "081");
        long familyId = createFamily(owner, "空房子");

        String body = callAuth(post("/api/families/" + familyId + "/delete-request"), owner,
                "{\"confirmName\":\"空房子\"}");
        assertThat(JsonPath.<Boolean>read(body, "$.data.emptyFamily")).isTrue();
        assertThat(JsonPath.<Number>read(body, "$.data.remainingSeconds").intValue()).isZero();
        assertThat(JsonPath.<Boolean>read(body, "$.data.canConfirm")).isTrue();

        // 不等 7 天，直接确认就该成功
        String confirm = callAuth(post("/api/families/" + familyId + "/delete-confirm"), owner, null);
        assertThat(JsonPath.<String>read(confirm, "$.data.status")).isEqualTo("purging");
    }

    @Test
    @DisplayName("有宝宝但没日记的家庭不是空家庭，仍要走满冷静期")
    void familyWithChildIsNotEmpty() throws Exception {
        String owner = login("fd-owner-10", PHONE_BASE + "091");
        long familyId = createFamily(owner, "有娃");
        addChild(familyId, owner, "朵朵");

        String body = callAuth(post("/api/families/" + familyId + "/delete-request"), owner,
                "{\"confirmName\":\"有娃\"}");
        assertThat(JsonPath.<Boolean>read(body, "$.data.emptyFamily"))
                .as("有宝宝档案就不是空家庭").isFalse();
        assertThat(JsonPath.<Number>read(body, "$.data.remainingSeconds").intValue())
                .isGreaterThan(0);
    }

    // ------------------------------------------------------------------ 后台遍历

    @Test
    @DisplayName("后台遍历：日记/点赞/评论/图片/宝宝/生长记录/接种/绑定/关系/邀请都置位，最后家庭自己置位")
    void backgroundPurge() throws Exception {
        String owner = login("fd-owner-11", PHONE_BASE + "101");
        long familyId = createFamily(owner, "清理家");
        long childId = addChild(familyId, owner, "朵朵");
        long fileId = upload(familyId, owner);
        long diaryId = postImageDiary(familyId, owner, childId, "带图的", fileId);

        // 建档即物化 22 剂免疫规划；再补一条生长记录。
        // 这两张都是 V14 / V16 之后才有的表，清理链最容易忘——忘了不报错，只是永远删不掉
        callAuth(post("/api/families/" + familyId + "/children/" + childId + "/growth"), owner,
                "{\"measuredOn\":\"2026-05-10\",\"heightCm\":70.1,\"weightKg\":8.2}");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM child_vaccination "
                + "WHERE family_id = ? AND deleted_seq = 0", Integer.class, familyId))
                .as("建档自动物化的接种计划").isEqualTo(22);

        // 点赞与评论没有写接口（本期只有表），直接造：它们是"会长的表"里最容易被漏掉的两张
        long now = System.currentTimeMillis();
        jdbc.update("INSERT INTO diary_like(diary_id, family_id, member_id, user_id, created_at, deleted_seq) "
                + "VALUES (?, ?, ?, ?, ?, 0)", diaryId, familyId, memberIdOf(familyId, userIdOf(owner)),
                userIdOf(owner), now);
        jdbc.update("INSERT INTO diary_comment(diary_id, family_id, author_member_id, author_user_id, "
                + "content_type, content, status, created_at, deleted_seq) "
                + "VALUES (?, ?, ?, ?, 'text', '好看', 'normal', ?, 0)",
                diaryId, familyId, memberIdOf(familyId, userIdOf(owner)), userIdOf(owner), now);

        String phone = PHONE_BASE + "102";
        String guest = login("fd-guest-11", phone);
        long inviteId = invite(owner, familyId, phone);

        callAuth(post("/api/families/" + familyId + "/delete-request"), owner,
                "{\"confirmName\":\"清理家\"}");
        expireCoolDown(familyId);
        callAuth(post("/api/families/" + familyId + "/delete-confirm"), owner, null);

        // 同步阶段只做了"移成员"，数据此时一条都没动 —— 这正是不卡住用户的原因
        assertThat(jdbc.queryForObject("SELECT deleted_seq FROM diary WHERE id = ?", Long.class, diaryId))
                .isZero();

        FamilyPurger.Result result = purger.purge();
        assertThat(result.finished()).contains(familyId);

        assertThat(jdbc.queryForObject("SELECT deleted_seq FROM diary WHERE id = ?", Long.class, diaryId))
                .as("deleted_seq 置成 id，不是 1").isEqualTo(diaryId);
        assertThat(diaryImageIntact(diaryId)).as("diary_image 跟着日记走，不单独删").isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM diary_like "
                + "WHERE family_id = ? AND deleted_seq = 0", Integer.class, familyId)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM diary_comment "
                + "WHERE family_id = ? AND deleted_seq = 0", Integer.class, familyId)).isZero();

        // 图片进回收站而不是直接删盘：留着 30 天给客服兜底
        assertThat(jdbc.queryForObject("SELECT status FROM file_asset WHERE id = ?", String.class, fileId))
                .isEqualTo("recycled");
        assertThat(jdbc.queryForObject("SELECT purge_at FROM file_asset WHERE id = ?", Long.class, fileId))
                .isGreaterThan(System.currentTimeMillis() + 29 * DAY);

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM child "
                + "WHERE family_id = ? AND deleted_seq = 0", Integer.class, familyId)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM family_invite "
                + "WHERE family_id = ? AND deleted_seq = 0", Integer.class, familyId)).isZero();

        // 孩子名下的两张内容表：宝宝行没了、它们还在，就成了"查不到也删不掉"的孤儿行
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM growth_record "
                + "WHERE family_id = ? AND deleted_seq = 0", Integer.class, familyId))
                .as("生长记录不能留在家庭里").isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM child_vaccination "
                + "WHERE family_id = ? AND deleted_seq = 0", Integer.class, familyId))
                .as("接种计划不能留在家庭里").isZero();
        // 置的是 id 不是 1：唯一索引里 deleted_seq 参与唯一性
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM child_vaccination "
                + "WHERE family_id = ? AND deleted_seq = 1", Integer.class, familyId)).isZero();

        // 家庭自己最后置位：终态不用 status 表达，看 deleted_seq != 0
        assertThat(jdbc.queryForObject("SELECT deleted_seq FROM family WHERE id = ?", Long.class, familyId))
                .isEqualTo(familyId);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM family "
                + "WHERE status = 'purging' AND deleted_seq = 0", Integer.class)).isZero();

        // 再跑一轮：什么都不该动（幂等）
        FamilyPurger.Result again = purger.purge();
        assertThat(again.scanned()).isZero();
        assertThat(result.unfinished()).isEmpty();
    }

    @Test
    @DisplayName("遍历中断后接着跑：purging + deleted_seq=0 就是进度本身，不需要进度表")
    void backgroundPurgeResumes() throws Exception {
        String owner = login("fd-owner-12", PHONE_BASE + "111");
        long familyId = createFamily(owner, "断点家");
        long childId = addChild(familyId, owner, "朵朵");
        long diaryId1 = postDiaryWithTitle(familyId, owner, childId, "一");
        long diaryId2 = postDiaryWithTitle(familyId, owner, childId, "二");

        callAuth(post("/api/families/" + familyId + "/delete-request"), owner,
                "{\"confirmName\":\"断点家\"}");
        expireCoolDown(familyId);
        callAuth(post("/api/families/" + familyId + "/delete-confirm"), owner, null);

        // 模拟"上一轮清了一半就挂了"：日记已删、家庭还没收尾
        jdbc.update("UPDATE diary SET deleted_seq = id, deleted_at = ? WHERE id = ?",
                System.currentTimeMillis(), diaryId1);

        FamilyPurger.Result result = purger.purge();
        assertThat(result.finished()).contains(familyId);
        assertThat(jdbc.queryForObject("SELECT deleted_seq FROM diary WHERE id = ?", Long.class, diaryId2))
                .isEqualTo(diaryId2);
        assertThat(jdbc.queryForObject("SELECT deleted_seq FROM family WHERE id = ?", Long.class, familyId))
                .as("收尾照常").isEqualTo(familyId);
    }

    // ------------------------------------------------------------------ 辅助

    private long invite(String token, long familyId, String phone) throws Exception {
        return JsonPath.<Number>read(callAuth(post("/api/families/" + familyId + "/invites"), token,
                "{\"inviteeType\":\"phone\",\"inviteeValue\":\"" + phone + "\",\"presetRole\":\"parent\"}"),
                "$.data.inviteId").longValue();
    }

    private long postDiaryWithTitle(long familyId, String token, long childId, String title)
            throws Exception {
        return JsonPath.<Number>read(callAuth(post("/api/families/" + familyId + "/diaries"), token,
                "{\"childId\":" + childId + ",\"title\":\"" + title + "\",\"content\":\"正文\"}"),
                "$.data.diaryId").longValue();
    }

    private long upload(long familyId, String token) throws Exception {
        MockMultipartFile part = new MockMultipartFile("file", "a.png", "image/png", png());
        String body = mvc.perform(multipart("/api/families/" + familyId + "/files/images").file(part)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        return JsonPath.<Number>read(body, "$.data.fileId").longValue();
    }

    private long postImageDiary(long familyId, String token, long childId, String title, long fileId)
            throws Exception {
        return JsonPath.<Number>read(callAuth(post("/api/families/" + familyId + "/diaries"), token,
                "{\"childId\":" + childId + ",\"title\":\"" + title + "\",\"fileIds\":[" + fileId + "]}"),
                "$.data.diaryId").longValue();
    }

    /**
     * 把冷静期推到过去，等价于"等了 7 天"。
     *
     * <p>改的是那条 CAS 判的同一列（{@code purge_available_at}），不是 mock 时钟——
     * 用例层读的就是这个快照值，改它和改时间等价，但不需要给 Clock 开一个测试口子。
     */
    private void expireCoolDown(long familyId) {
        jdbc.update("UPDATE family SET purge_available_at = ? WHERE id = ?",
                System.currentTimeMillis() - 1000, familyId);
    }

    private String familyStatus(long familyId) {
        return jdbc.queryForObject("SELECT status FROM family WHERE id = ?", String.class, familyId);
    }

    private int activeMembers(long familyId) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM family_member "
                + "WHERE family_id = ? AND status = 'active'", Integer.class, familyId);
    }

    private int diaryImageIntact(long diaryId) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM diary_image WHERE diary_id = ?",
                Integer.class, diaryId);
    }

    private String roleOf(long familyId, long userId) {
        return jdbc.queryForObject("SELECT role FROM family_member "
                + "WHERE family_id = ? AND user_id = ? AND status = 'active'", String.class, familyId, userId);
    }

    private long memberIdOf(long familyId, long userId) {
        return jdbc.queryForObject("SELECT id FROM family_member "
                + "WHERE family_id = ? AND user_id = ? AND status = 'active'", Long.class, familyId, userId);
    }

    private static byte[] png() throws Exception {
        BufferedImage image = new BufferedImage(4, 3, BufferedImage.TYPE_INT_RGB);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(image, "png", out);
        return out.toByteArray();
    }
}
