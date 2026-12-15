package io.github.lemnum.growth.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import javax.imageio.ImageIO;
import org.springframework.mock.web.MockMultipartFile;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * 人工审核工作台（{@code /api/moderation}）：队列范围、一键通过/拒绝、可见性合并、编辑重置。
 *
 * <p><b>为什么跑在 {@code mock-verdict=reject} 的容器里</b>：待审队列只收
 * {@code audit_status <> 'pass'} 的行，默认容器（全部通过）根本造不出队列。
 * 裁决是容器启动时注入的，改不了，所以这个类要单独一个运行档位——
 * 与 {@link DiaryAuditRejectE2ETest} 同一个理由，也共用同一个 Spring 上下文。
 *
 * <p>这组用例守的是"人工结论"这一轴的七条规则：
 * <ol>
 *   <li>没有任何 {@code is_super} 的人靠 {@code diary.audit.manual} 一个权限点就能审；
 *       没有它的人是 {@code 403/3021}，不是 {@code 3007}（那是家庭域的码）</li>
 *   <li>队列只收 reject + auditing，且"已人工审过""已被机器放行""已删除"一律出队</li>
 *   <li>人工通过<b>不覆写</b>机器字段：{@code audit_status} 还是 reject，家人却能看见</li>
 *   <li>人工拒绝必须带理由，理由落库给作者自看，家人仍然看不见</li>
 *   <li>同一目标审第二次是 {@code 409/5018}，后写的人不能改掉前一个人的决定</li>
 *   <li><b>人工通过后作者一编辑，人工结论被清回 none</b>——否则"改两个字"就是免审通道</li>
 *   <li>审核员能审自己的日记：队列没有作者回避</li>
 * </ol>
 *
 * <p>手机号独占 {@code 13160000xxx} 段（见 {@link E2eSupport} 的号段登记表）。
 */
@SpringBootTest(properties = "app.audit.mock-verdict=reject")
@Import(CapturingSmsConfig.class)
class ModerationE2ETest extends E2eSupport {

    // ------------------------------------------------------------------ ① 权限边界

    @Test
    @DisplayName("没有 diary.audit.manual：列表、详情、决策一律 403/3021")
    void normalUserHasNoAccess() throws Exception {
        String normal = join("plain", "13160001001");

        // 三条路径都要拦：只拦列表的话，详情与决策就成了绕过入口
        assertThat(codeOf(expectAs(get("/api/moderation/diaries"), 403, null, normal)))
                .isEqualTo(3021);
        assertThat(codeOf(expectAs(get("/api/moderation/diaries/1"), 403, null, normal)))
                .isEqualTo(3021);
        assertThat(codeOf(expectAs(post("/api/moderation/diaries/1/decision"), 403,
                "{\"decision\":\"pass\"}", normal))).isEqualTo(3021);

        // 3021 是系统级无权限码，不是家庭域的 3007：前者"你这个角色没这个权限点"，
        // 后者"你不是这个家的创建者/作者"。混用会让前端无法区分该提示什么
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM sys_permission WHERE perm_code = 'diary.audit.manual'",
                Integer.class)).isEqualTo(1);
    }

    // ------------------------------------------------------------------ ② 管理员天然能审

    @Test
    @DisplayName("管理员不挂 ROLE_AUDITOR 也能审：is_super 直接放行")
    void adminModeratesWithoutExtraRole() throws Exception {
        String author = join("admin-author", "13160002001");
        long familyId = createFamily(author, "管理员审的家");
        long childId = addChild(familyId, author, "宝宝");
        long diaryId = postRejected(familyId, childId, author, "等着管理员看");

        String admin = login("mock:openid-mod-admin", "13160009001");
        long adminId = userIdOf(admin);
        grantRole(adminId, "ROLE_ADMIN");
        // 只给 ROLE_ADMIN，刻意不给 ROLE_AUDITOR：管理员靠 sys_role.is_super 超然，
        // 不需要再挂一个"审核员"身份（挂上反而说明鉴权还在靠角色码）
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM sys_user_role ur
                  JOIN sys_role r ON r.id = ur.role_id
                 WHERE ur.user_id = ? AND ur.deleted_seq = 0 AND r.role_code = 'ROLE_AUDITOR'
                """, Integer.class, adminId)).isZero();

        assertThat(queueIds(admin, null)).anyMatch(id -> id.longValue() == diaryId);

        String decided = callAuth(post("/api/moderation/diaries/" + diaryId + "/decision"),
                admin, "{\"decision\":\"pass\"}");
        assertThat(JsonPath.<String>read(decided, "$.data.manualAuditStatus")).isEqualTo("pass");
        assertThat(jdbc.queryForObject("SELECT manual_audit_by FROM diary WHERE id = ?",
                Long.class, diaryId)).isEqualTo(adminId);
    }

    // ------------------------------------------------------------------ ③ 队列范围

    @Test
    @DisplayName("队列只收 reject + auditing：pass、已人工审、已删除一律出队")
    void queueHoldsOnlyUnreviewedMachineFailures() throws Exception {
        String author = join("queue-author", "13160003001");
        long familyId = createFamily(author, "队列的家");
        long childId = addChild(familyId, author, "宝宝");
        String auditor = auditor("queue-auditor", "13160003002");

        long rejected = postRejected(familyId, childId, author, "机器驳回的");
        long pending = postRejected(familyId, childId, author, "还没出结论的");
        long passed = postRejected(familyId, childId, author, "机器放行的");
        long removed = postRejected(familyId, childId, author, "已经删掉的");
        long decided = postRejected(familyId, childId, author, "人工审过的");

        // 三条 fixture 直接改库：接口造不出这三种状态（auditing 要等超时、pass 要换个容器、
        // 删除走的是业务流且与队列无关）。改的是机器轴，人工轴保持 none，
        // 断言的是"排队的条件"，不是"怎么变成这个状态的"
        setMachineStatus(pending, "auditing");
        setMachineStatus(passed, "pass");
        jdbc.update("UPDATE diary SET deleted_seq = 1, deleted_at = ?, deleted_by = ? WHERE id = ?",
                System.currentTimeMillis(), userIdOf(author), removed);
        callAuth(post("/api/moderation/diaries/" + decided + "/decision"), auditor,
                "{\"decision\":\"pass\"}");

        List<Number> all = queueIds(auditor, null);
        assertThat(all).anyMatch(id -> id.longValue() == rejected);
        assertThat(all).anyMatch(id -> id.longValue() == pending);
        assertThat(all)
                .as("机器已放行 / 已删除 / 已人工审的都不该再出现")
                .noneMatch(id -> id.longValue() == passed
                        || id.longValue() == removed
                        || id.longValue() == decided);

        // tab 分得开：驳回的只进 rejected、待审的只进 pending
        List<Number> onlyRejected = queueIds(auditor, "rejected");
        assertThat(onlyRejected).anyMatch(id -> id.longValue() == rejected);
        assertThat(onlyRejected).noneMatch(id -> id.longValue() == pending);

        List<Number> onlyPending = queueIds(auditor, "pending");
        assertThat(onlyPending).anyMatch(id -> id.longValue() == pending);
        assertThat(onlyPending).noneMatch(id -> id.longValue() == rejected);

        // 详情与列表同一套不变式：给出了 id 也看不到正常人能看的日记（防 ID 遍历）
        assertThat(codeOf(expectAs(get("/api/moderation/diaries/" + passed), 404, null, auditor)))
                .isEqualTo(4006);
        assertThat(codeOf(expectAs(get("/api/moderation/diaries/" + decided), 404, null, auditor)))
                .isEqualTo(4006);
    }

    // ------------------------------------------------------------------ ④ 人工通过 → 全家可见

    @Test
    @DisplayName("人工通过后家人可见，且机器 reject 不被覆写（两轴并存）")
    void manualPassBeatsMachineReject() throws Exception {
        String author = join("pass-author", "13160004001");
        long familyId = createFamily(author, "人工放行的家");
        long childId = addChild(familyId, author, "宝宝");

        String parent = join("pass-parent", "13160004002");
        joinAsParent(familyId, userIdOf(parent));
        String auditor = auditor("pass-auditor", "13160004003");

        long diaryId = postRejected(familyId, childId, author, "机器看错了");

        // 人工之前：作者看得见，家人看不见（时间轴空 + 详情 404）
        assertThat(codeOf(expectAs(get("/api/families/" + familyId + "/diaries/" + diaryId),
                404, null, parent))).isEqualTo(4006);
        assertThat(titlesFor(parent, familyId, childId)).isEmpty();

        String decided = callAuth(post("/api/moderation/diaries/" + diaryId + "/decision"),
                auditor, "{\"decision\":\"pass\"}");
        assertThat(JsonPath.<String>read(decided, "$.data.manualAuditStatus")).isEqualTo("pass");

        // 机器字段一动没动：人工结论是另一列。若把它写进 audit_status，
        // 下一次 refreshAudit 就会按机器结果重算并把它冲掉
        assertThat(jdbc.queryForObject("SELECT audit_status FROM diary WHERE id = ?",
                String.class, diaryId)).isEqualTo("reject");

        // 家人现在看得见：可见性是"机器通过 OR 人工通过 OR 作者本人"
        assertThat(titlesFor(parent, familyId, childId)).containsExactly("机器看错了");
        String parentView = callAuth(get("/api/families/" + familyId + "/diaries/" + diaryId),
                parent, null);
        assertThat(JsonPath.<String>read(parentView, "$.data.manualAuditStatus")).isEqualTo("pass");
        assertThat(JsonPath.<String>read(parentView, "$.data.auditStatus")).isEqualTo("reject");

        // 作者这边也带人工结论，前端才能把"未通过"角标换掉
        String authorView = callAuth(get("/api/families/" + familyId + "/diaries/" + diaryId),
                author, null);
        assertThat(JsonPath.<String>read(authorView, "$.data.manualAuditStatus")).isEqualTo("pass");

        // 时间轴卡片也必须带人工结论：否则机器 audit_status 仍是 reject，
        // 列表页只能画出"未通过"，出现"内容已放行、角标还写着未通过"的矛盾
        String timeline = callAuth(get("/api/families/" + familyId + "/diaries?childId=" + childId),
                author, null);
        assertThat(JsonPath.<String>read(timeline, "$.data[0].manualAuditStatus")).isEqualTo("pass");
        assertThat(JsonPath.<String>read(timeline, "$.data[0].auditStatus")).isEqualTo("reject");
    }

    // ------------------------------------------------------------------ ⑤ 人工拒绝

    @Test
    @DisplayName("拒绝必须带理由：理由落库、作者可见、家人仍不可见、审计留痕")
    void manualRejectStoresReasonForAuthorOnly() throws Exception {
        String author = join("reject-author", "13160005001");
        long familyId = createFamily(author, "人工驳回的家");
        long childId = addChild(familyId, author, "宝宝");

        String parent = join("reject-parent", "13160005002");
        joinAsParent(familyId, userIdOf(parent));
        String auditor = auditor("reject-auditor", "13160005003");
        long auditorId = userIdOf(auditor);

        long diaryId = postRejected(familyId, childId, author, "还是不合适");
        String url = "/api/moderation/diaries/" + diaryId + "/decision";

        // 三种非法输入各自一个码：结论不合法是 1039（参数错），理由不合法是 1050（业务约束）
        assertThat(codeOf(expectAs(post(url), 400, "{\"decision\":\"maybe\"}", auditor)))
                .isEqualTo(1039);
        assertThat(codeOf(expectAs(post(url), 400, "{\"decision\":\"reject\"}", auditor)))
                .isEqualTo(1050);
        assertThat(codeOf(expectAs(post(url), 400,
                "{\"decision\":\"reject\",\"reason\":\"" + "太".repeat(201) + "\"}", auditor)))
                .isEqualTo(1050);
        // 三次都没写进去：校验必须在 CAS 之前，否则一条非法请求会把条目从队列里踢掉
        assertThat(jdbc.queryForObject("SELECT manual_audit_status FROM diary WHERE id = ?",
                String.class, diaryId)).isEqualTo("none");

        String reason = "第 1 张图里有其他小朋友的正脸，请换一张";
        String decided = callAuth(post(url), auditor,
                "{\"decision\":\"reject\",\"reason\":\"" + reason + "\"}");
        assertThat(JsonPath.<String>read(decided, "$.data.manualAuditStatus")).isEqualTo("reject");

        // 落库三件套：谁审的、什么时候、为什么
        assertThat(jdbc.queryForObject("SELECT manual_audit_status FROM diary WHERE id = ?",
                String.class, diaryId)).isEqualTo("reject");
        assertThat(jdbc.queryForObject("SELECT manual_audit_by FROM diary WHERE id = ?",
                Long.class, diaryId)).isEqualTo(auditorId);
        assertThat(jdbc.queryForObject("SELECT manual_audit_reason FROM diary WHERE id = ?",
                String.class, diaryId)).isEqualTo(reason);

        // 审计留痕：改了却查不到，比没有审计更糟
        assertThat(jdbc.queryForObject(
                "SELECT action FROM sys_admin_log WHERE target_type = 'diary' AND target_id = ? "
                        + "ORDER BY id DESC LIMIT 1", String.class, diaryId))
                .isEqualTo("diary.manual_audit.reject");

        // 作者看得到理由（没有通知通道，只能靠详情这一句）
        String authorView = callAuth(get("/api/families/" + familyId + "/diaries/" + diaryId),
                author, null);
        assertThat(JsonPath.<String>read(authorView, "$.data.manualAuditStatus")).isEqualTo("reject");
        assertThat(JsonPath.<String>read(authorView, "$.data.manualAuditReason")).isEqualTo(reason);

        // 家人仍然看不见：人工拒绝不放行，机器拒绝也还在
        assertThat(codeOf(expectAs(get("/api/families/" + familyId + "/diaries/" + diaryId),
                404, null, parent))).isEqualTo(4006);
        assertThat(titlesFor(parent, familyId, childId)).isEmpty();

        // 审过就出队
        assertThat(queueIds(auditor, null)).noneMatch(id -> id.longValue() == diaryId);
    }

    // ------------------------------------------------------------------ ⑥ 二次决策

    @Test
    @DisplayName("同一目标审第二次是 409/5018，后写的人不覆盖前一个人的决定")
    void secondDecisionConflicts() throws Exception {
        String author = join("conflict-author", "13160006001");
        long familyId = createFamily(author, "抢审的家");
        long childId = addChild(familyId, author, "宝宝");
        String first = auditor("conflict-first", "13160006003");
        String second = auditor("conflict-second", "13160006004");

        long diaryId = postRejected(familyId, childId, author, "两个人同时看到");
        String url = "/api/moderation/diaries/" + diaryId + "/decision";

        callAuth(post(url), first, "{\"decision\":\"pass\"}");

        // 第二个人手上的列表已经过期，点下去就是这里的 409：前端刷新，不重试
        assertThat(codeOf(expectAs(post(url), 409,
                "{\"decision\":\"reject\",\"reason\":\"我觉得不行\"}", second))).isEqualTo(5018);

        // 前一个人的结论还在：覆盖等于审计里出现两条互相矛盾的记录
        assertThat(jdbc.queryForObject("SELECT manual_audit_status FROM diary WHERE id = ?",
                String.class, diaryId)).isEqualTo("pass");
        assertThat(jdbc.queryForObject("SELECT manual_audit_by FROM diary WHERE id = ?",
                Long.class, diaryId)).isEqualTo(userIdOf(first));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sys_admin_log "
                + "WHERE target_type = 'diary' AND target_id = ?", Integer.class, diaryId))
                .as("只有第一条决策留痕").isEqualTo(1);
    }

    // ------------------------------------------------------------------ ⑦ 编辑重置（最关键）

    @Test
    @DisplayName("人工通过后作者一编辑，人工结论清回 none，家人立刻看不见")
    void editAfterManualPassResetsToQueue() throws Exception {
        String author = join("reset-author", "13160007001");
        long familyId = createFamily(author, "改过重审的家");
        long childId = addChild(familyId, author, "宝宝");
        String parent = join("reset-parent", "13160007002");
        joinAsParent(familyId, userIdOf(parent));
        String auditor = auditor("reset-auditor", "13160007003");

        long diaryId = postRejected(familyId, childId, author, "原始标题");
        callAuth(post("/api/moderation/diaries/" + diaryId + "/decision"), auditor,
                "{\"decision\":\"pass\"}");
        assertThat(titlesFor(parent, familyId, childId)).containsExactly("原始标题");

        // 作者改内容：人工通过不能变成"改什么都免审"的通行证。
        // 清空写在 updateContent 的同一条 UPDATE 里（不是业务层先读后写），
        // 两个人同时编辑时不会留下"内容新、人工结论旧"的行
        callExpect(put("/api/families/" + familyId + "/diaries/" + diaryId), 200, author,
                "{\"title\":\"改过的标题\",\"content\":\"改过的正文\"}");

        assertThat(jdbc.queryForObject("SELECT manual_audit_status FROM diary WHERE id = ?",
                String.class, diaryId)).isEqualTo("none");
        assertThat(jdbc.queryForObject("SELECT manual_audit_by FROM diary WHERE id = ?",
                Long.class, diaryId)).isNull();
        assertThat(jdbc.queryForObject("SELECT manual_audit_reason FROM diary WHERE id = ?",
                String.class, diaryId)).isNull();

        // 家人立刻看不见（新内容还没审出来，机器结论不是 pass）
        assertThat(codeOf(expectAs(get("/api/families/" + familyId + "/diaries/" + diaryId),
                404, null, parent))).isEqualTo(4006);
        assertThat(titlesFor(parent, familyId, childId)).isEmpty();

        // 并且重新回到队列里等审
        awaitDiarySegments(diaryId, "reject", 15000);
        assertThat(queueIds(auditor, null)).anyMatch(id -> id.longValue() == diaryId);
    }

    @Test
    @DisplayName("纯调图片顺序：人工通过保留，未变的驳回图片不会让整篇变回未通过，文本不重审")
    void reorderImagesKeepsManualPassAndSkipsReaudit() throws Exception {
        String author = join("order-author", "13160000021");
        long familyId = createFamily(author, "调顺序的家");
        long childId = addChild(familyId, author, "宝宝");
        String parent = join("order-parent", "13160000022");
        joinAsParent(familyId, userIdOf(parent));
        String auditor = auditor("order-auditor", "13160000023");

        long first = uploadImage(familyId, author, png(2, 2));
        long second = uploadImage(familyId, author, png(3, 3));
        long diaryId = postWithImages(familyId, author, childId, "有序的", List.of(first, second));
        // 没有正文：只等标题 reject 落库（聚合先于图片变 reject），图片结论下面单独等
        assertThat(awaitDiaryAudit(diaryId, "reject", 15000)).isTrue();
        assertThat(awaitFileAudit(first, "reject", 15000)).isTrue();
        assertThat(awaitFileAudit(second, "reject", 15000)).isTrue();
        awaitDiaryAudit(diaryId, "reject", 15000);

        // 人工放行整篇：机器 audit_status 仍是 reject，可见性由 manual=pass 兜底
        callAuth(post("/api/moderation/diaries/" + diaryId + "/decision"), auditor,
                "{\"decision\":\"pass\"}");
        assertThat(titlesFor(parent, familyId, childId)).containsExactly("有序的");

        // 只调顺序：标题/正文原样带回（前端就是这么发的），fileIds 反过来
        String body = callAuth(put("/api/families/" + familyId + "/diaries/" + diaryId), author,
                "{\"title\":\"有序的\",\"content\":\"\",\"fileIds\":[" + second + "," + first + "]}");

        // 顺序生效，人工结论还在：未改变的驳回图片不能再让整篇变成未通过
        assertThat(JsonPath.<Number>read(body, "$.data.images[0].fileId").longValue()).isEqualTo(second);
        assertThat(JsonPath.<Number>read(body, "$.data.images[1].fileId").longValue()).isEqualTo(first);
        assertThat(JsonPath.<String>read(body, "$.data.manualAuditStatus")).isEqualTo("pass");
        assertThat(JsonPath.<String>read(body, "$.data.auditStatus")).isEqualTo("reject");
        assertThat(jdbc.queryForObject("SELECT manual_audit_status FROM diary WHERE id = ?",
                String.class, diaryId)).isEqualTo("pass");
        assertThat(jdbc.queryForObject("SELECT manual_audit_by FROM diary WHERE id = ?",
                Long.class, diaryId)).isNotNull();
        // 文本没变，分段状态原样保留（仍是 reject，没有被重新打回 auditing 再送一轮）
        assertThat(jdbc.queryForObject("SELECT title_audit_status FROM diary WHERE id = ?",
                String.class, diaryId)).isEqualTo("reject");
        assertThat(jdbc.queryForObject("SELECT text_audit_status FROM diary WHERE id = ?",
                String.class, diaryId)).isEqualTo("pass");

        // 家人仍然看得到（人工通过压过机器驳回）
        assertThat(titlesFor(parent, familyId, childId)).containsExactly("有序的");
        callExpect(get("/api/families/" + familyId + "/diaries/" + diaryId), 200, parent, null);
    }

    @Test
    @DisplayName("调顺序时加新图：人工结论清回 none，新图仍要 API 审核，未变的文本不重审")
    void addingNewImageResetsManualPassAndAuditsNewImage() throws Exception {
        String author = join("addimg-author", "13160000031");
        long familyId = createFamily(author, "加新图的家");
        long childId = addChild(familyId, author, "宝宝");
        String parent = join("addimg-parent", "13160000032");
        joinAsParent(familyId, userIdOf(parent));
        String auditor = auditor("addimg-auditor", "13160000033");

        long old = uploadImage(familyId, author, png(2, 2));
        long diaryId = postWithImages(familyId, author, childId, "加新图", List.of(old));
        assertThat(awaitDiaryAudit(diaryId, "reject", 15000)).isTrue();
        assertThat(awaitFileAudit(old, "reject", 15000)).isTrue();
        awaitDiaryAudit(diaryId, "reject", 15000);

        callAuth(post("/api/moderation/diaries/" + diaryId + "/decision"), auditor,
                "{\"decision\":\"pass\"}");
        assertThat(titlesFor(parent, familyId, childId)).containsExactly("加新图");

        long fresh = uploadImage(familyId, author, png(4, 4));
        assertThat(jdbc.queryForObject("SELECT audit_status FROM file_asset WHERE id = ?",
                String.class, fresh)).isEqualTo("auditing");

        String body = callAuth(put("/api/families/" + familyId + "/diaries/" + diaryId), author,
                "{\"title\":\"加新图\",\"content\":\"\",\"fileIds\":[" + old + "," + fresh + "]}");

        // 新图进来 → 人工通过作废（必须重新走审核，否则"先过审再加图"是免审通道）
        assertThat(JsonPath.<String>read(body, "$.data.manualAuditStatus")).isEqualTo("none");
        assertThat(jdbc.queryForObject("SELECT manual_audit_status FROM diary WHERE id = ?",
                String.class, diaryId)).isEqualTo("none");
        assertThat(jdbc.queryForObject("SELECT manual_audit_by FROM diary WHERE id = ?",
                Long.class, diaryId)).isNull();
        // 标题没变，不被重新送审（仍是 reject，不是 auditing）
        assertThat(jdbc.queryForObject("SELECT title_audit_status FROM diary WHERE id = ?",
                String.class, diaryId)).isEqualTo("reject");

        // 新图被送审并得出结论；人工结论已清，家人重新看不到
        assertThat(awaitFileAudit(fresh, "reject", 15000)).isTrue();
        awaitDiaryAudit(diaryId, "reject", 5000);
        assertThat(titlesFor(parent, familyId, childId)).isEmpty();
        // 回到待审队列（manual=none + 机器 reject）
        assertThat(queueIds(auditor, null)).anyMatch(id -> id.longValue() == diaryId);
    }

    // ------------------------------------------------------------------ ⑧ 审自己的

    @Test
    @DisplayName("审核员能审自己的日记：队列没有作者回避")
    void auditorMayAuditOwnDiary() throws Exception {
        String auditor = auditor("self-auditor", "13160008001");
        long familyId = createFamily(auditor, "审核员自己的家");
        long childId = addChild(familyId, auditor, "宝宝");

        long diaryId = postRejected(familyId, childId, auditor, "我自己发的");

        // 队列 SQL 里没有任何 author_user_id 条件：这一条是有意为之。
        // 审核员在自己家就是普通家长，凭什么他就不能自审——真的漏审由管理员兜底
        assertThat(queueIds(auditor, null)).anyMatch(id -> id.longValue() == diaryId);

        String view = callAuth(get("/api/moderation/diaries/" + diaryId), auditor, null);
        assertThat(JsonPath.<Number>read(view, "$.data.item.diaryId").longValue()).isEqualTo(diaryId);
        assertThat(JsonPath.<Number>read(view, "$.data.item.authorUserId").longValue())
                .isEqualTo(userIdOf(auditor));

        String decided = callAuth(post("/api/moderation/diaries/" + diaryId + "/decision"),
                auditor, "{\"decision\":\"pass\"}");
        assertThat(JsonPath.<String>read(decided, "$.data.manualAuditStatus")).isEqualTo("pass");
    }

    // ------------------------------------------------------------------ helpers

    /** 登录并造一个没有特殊角色的普通账号。 */
    private String join(String openid, String phone) throws Exception {
        return login("mock:openid-mod-" + openid, phone);
    }

    /** 普通账号 + {@code ROLE_AUDITOR}：不是超管，只有 {@code diary.audit.manual} 一个权限点。 */
    private String auditor(String openid, String phone) throws Exception {
        String token = join(openid, phone);
        grantRole(userIdOf(token), "ROLE_AUDITOR");
        return token;
    }

    /**
     * 直接写 {@code sys_user_role}，理由同 {@code AdminManagementE2ETest#grantAdmin}：
     * 走接口要先有一个管理员，而"管理员怎么分配角色"由那边的用例专门覆盖。
     */
    private void grantRole(long userId, String roleCode) {
        Long roleId = jdbc.queryForObject(
                "SELECT id FROM sys_role WHERE role_code = ? AND deleted_seq = 0", Long.class, roleCode);
        Integer has = jdbc.queryForObject("SELECT COUNT(*) FROM sys_user_role "
                + "WHERE user_id = ? AND role_id = ? AND deleted_seq = 0", Integer.class, userId, roleId);
        if (has != null && has > 0) {
            return;
        }
        jdbc.update("INSERT INTO sys_user_role(user_id, role_id, granted_at, deleted_seq) "
                + "VALUES (?, ?, ?, 0)", userId, roleId, System.currentTimeMillis());
    }

    /** 上传一张图换取 fileId（驳回容器里上传阶段不审核，图片仍是 auditing）。 */
    private long uploadImage(long familyId, String token, byte[] png) throws Exception {
        MockMultipartFile part = new MockMultipartFile("file", "img.png", "image/png", png);
        String body = mvc.perform(multipart("/api/families/" + familyId + "/files/images").file(part)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        return JsonPath.<Number>read(body, "$.data.fileId").longValue();
    }

    /** 发一条带图日记，返回 diaryId（不等待审核；调用方按需等分段/图片）。 */
    private long postWithImages(long familyId, String token, long childId,
                                String title, List<Long> fileIds) throws Exception {
        String body = "{\"childId\":" + childId + ",\"title\":\"" + title + "\","
                + "\"fileIds\":" + fileIds + "}";
        return JsonPath.<Number>read(
                callAuth(post("/api/families/" + familyId + "/diaries"), token, body),
                "$.data.diaryId").longValue();
    }

    /** 等一张图的审核结论落库。 */
    private boolean awaitFileAudit(long fileId, String expected, long timeoutMillis)
            throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMillis;
        while (System.currentTimeMillis() < deadline) {
            String got = jdbc.queryForObject("SELECT audit_status FROM file_asset WHERE id = ?",
                    String.class, fileId);
            if (expected.equals(got)) {
                return true;
            }
            Thread.sleep(50);
        }
        return false;
    }

    private static byte[] png(int width, int height) throws Exception {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(image, "png", out);
        return out.toByteArray();
    }

    /** 发一条日记并等机器驳回落地（驳回容器里每条都会走到 reject）。 */
    private long postRejected(long familyId, long childId, String token, String title)
            throws Exception {
        long diaryId = postDiaryId(familyId, token, childId, title, null);
        // 审核是异步的：不等的话，下一步查队列会撞上"还在 auditing"（虽然也在队列里，
        // 但 tab 断言会随机落到 pending）。等"两个分段都 reject"，不是等聚合值
        assertThat(awaitDiarySegments(diaryId, "reject", 15000)).isTrue();
        awaitDiaryAudit(diaryId, "reject", 15000);
        return diaryId;
    }

    /** 直接改机器轴：造"还没出结论"与"机器已放行"两种队列外/队列内的状态。 */
    private void setMachineStatus(long diaryId, String status) {
        jdbc.update("UPDATE diary SET audit_status = ?, title_audit_status = ?, "
                + "text_audit_status = ? WHERE id = ?", status, status, status, diaryId);
    }

    /** 工作台列表里的 diaryId。默认按 post_time 倒序，本类刚造的条目一定在最前面。 */
    private List<Number> queueIds(String token, String status) throws Exception {
        MockHttpServletRequestBuilder builder = get("/api/moderation/diaries").param("limit", "50");
        if (status != null) {
            builder = builder.param("status", status);
        }
        String body = callAuth(builder, token, null);
        return JsonPath.read(body, "$.data.items[*].diaryId");
    }

    /** 某人在某个宝宝的时间轴上能看到的标题。 */
    private List<String> titlesFor(String token, long familyId, long childId) throws Exception {
        String body = callAuth(get("/api/families/" + familyId + "/diaries?childId=" + childId),
                token, null);
        return JsonPath.read(body, "$.data[*].title");
    }

    private Integer codeOf(String json) {
        return JsonPath.read(json, "$.code");
    }

    /**
     * 断言失败响应。参数顺序是 {@code (请求, 期望状态, 请求体, token)}，
     * 与基座 {@code callExpect(请求, 状态, token, 请求体)} 的相邻两个字符串参数顺序相反——
     * 写反的症状是 401（token 被当成请求体），看起来像登录态坏了。这里包一层避免踩。
     */
    private String expectAs(MockHttpServletRequestBuilder builder, int httpStatus,
                            String body, String token) throws Exception {
        return callExpect(builder, httpStatus, token, body);
    }
}
