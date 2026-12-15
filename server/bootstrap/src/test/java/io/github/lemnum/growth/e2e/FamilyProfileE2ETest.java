package io.github.lemnum.growth.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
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
import java.util.Map;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;

/**
 * 家庭资料：改名 + 换封面（02 §S1 的 P1 补口）。
 *
 * <p>这一组用例围绕四个"必错的实现方式"：
 * <ol>
 *   <li><b>改名要立刻反映到列表</b>：名字只存一处（{@code family.name}），谁把它冗余进
 *       {@code family_member} 或前端缓存，这条会红</li>
 *   <li><b>封面必须是本家庭的图</b>（400/1028）：只校验"这个 fileId 存在"就等于允许
 *       把别人家的照片设成自己家的封面——{@code fileId} 是自增的，能被遍历</li>
 *   <li><b>封面图消失后不能返回死链</b>：封面通常取自相册，那条日记被删进回收站、
 *       又被清理之后，读接口要给 {@code null} 而不是一个 404 的地址</li>
 *   <li><b>整包替换</b>：{@code coverFileId} 不传 = 清除封面。这里刻意不用 PATCH——
 *       "字段缺失"与"传了 null"在 JSON 里分不清，而封面正好是能不能清空有歧义的字段</li>
 * </ol>
 *
 * <p>手机号独占 {@code 13191000xxx} 段。
 */
class FamilyProfileE2ETest extends E2eSupport {

    @Test
    @DisplayName("改名：创建者 200，列表与详情同时变，canEdit 为 true")
    void renameByOwner() throws Exception {
        String token = login("fp-owner-1", "13191000001");
        long familyId = createFamily(token, "旧名字");

        String before = callAuth(get("/api/families/" + familyId), token, null);
        assertThat(JsonPath.<String>read(before, "$.data.name")).isEqualTo("旧名字");
        assertThat(JsonPath.<Boolean>read(before, "$.data.canEdit")).isTrue();
        assertThat(JsonPath.<String>read(before, "$.data.coverUrl")).isNull();

        String updated = callAuth(put("/api/families/" + familyId), token,
                "{\"name\":\"新名字\"}");
        assertThat(JsonPath.<String>read(updated, "$.data.name")).isEqualTo("新名字");
        assertThat(JsonPath.<Number>read(updated, "$.data.familyId").longValue()).isEqualTo(familyId);

        // 列表里的名字也必须是新的：改名后前端不会主动重拉详情
        List<Map<String, Object>> families = JsonPath.read(
                callAuth(get("/api/families"), token, null), "$.data.families");
        assertThat(byFamilyId(families, familyId).get("name")).isEqualTo("新名字");
    }

    @Test
    @DisplayName("封面：取相册里的图，详情与列表都带 coverUrl")
    void coverFromAlbum() throws Exception {
        String token = login("fp-owner-2", "13191000002");
        long familyId = createFamily(token, "封面家");
        long childId = addChild(familyId, token, "朵朵");
        long fileId = uploadId(familyId, token);

        String body = callAuth(post("/api/families/" + familyId + "/diaries"), token,
                "{\"childId\":" + childId + ",\"title\":\"带图\",\"fileIds\":[" + fileId + "]}");
        assertThat(body).contains("diaryId");

        String updated = callAuth(put("/api/families/" + familyId), token,
                "{\"name\":\"封面家\",\"coverFileId\":" + fileId + "}");
        assertThat(JsonPath.<Number>read(updated, "$.data.coverFileId").longValue()).isEqualTo(fileId);
        assertThat(JsonPath.<String>read(updated, "$.data.coverUrl")).startsWith("/files/");

        List<Map<String, Object>> families = JsonPath.read(
                callAuth(get("/api/families"), token, null), "$.data.families");
        assertThat(byFamilyId(families, familyId).get("coverUrl")).isNotNull();

        // 清除：不传 coverFileId 就是清空（整包替换语义）
        String cleared = callAuth(put("/api/families/" + familyId), token, "{\"name\":\"封面家\"}");
        assertThat(JsonPath.<String>read(cleared, "$.data.coverUrl")).isNull();
        assertThat(JsonPath.<Object>read(cleared, "$.data.coverFileId")).isNull();
    }

    @Test
    @DisplayName("封面校验：别人家的图、不存在的 id 都是 400/1028")
    void coverMustBelongToFamily() throws Exception {
        String mine = login("fp-owner-3", "13191000003");
        long myFamily = createFamily(mine, "我家");
        String other = login("fp-owner-4", "13191000004");
        long otherFamily = createFamily(other, "他家");
        long otherChild = addChild(otherFamily, other, "别人家孩子");
        long otherFile = uploadId(otherFamily, other);
        callAuth(post("/api/families/" + otherFamily + "/diaries"), other,
                "{\"childId\":" + otherChild + ",\"title\":\"他家的图\",\"fileIds\":[" + otherFile + "]}");

        // 用别人家的 fileId 当我的封面：家庭鉴权过得了（我是我家的创建者），
        // 但封面候选查询会按 family_id 过滤掉——否则 ID 遍历就能把别人家的照片挂到自己首页
        String stolen = callExpect(put("/api/families/" + myFamily), 400, mine,
                "{\"name\":\"我家\",\"coverFileId\":" + otherFile + "}");
        assertThat(JsonPath.<Number>read(stolen, "$.code").intValue()).isEqualTo(1028);

        String missing = callExpect(put("/api/families/" + myFamily), 400, mine,
                "{\"name\":\"我家\",\"coverFileId\":99999999}");
        assertThat(JsonPath.<Number>read(missing, "$.code").intValue()).isEqualTo(1028);
    }

    @Test
    @DisplayName("封面图随日记被删进回收站后：coverUrl 变 null，不留死链")
    void coverDisappearsWithDiary() throws Exception {
        String token = login("fp-owner-5", "13191000005");
        long familyId = createFamily(token, "会消失的封面");
        long childId = addChild(familyId, token, "朵朵");
        long fileId = uploadId(familyId, token);
        long diaryId = JsonPath.<Number>read(
                callAuth(post("/api/families/" + familyId + "/diaries"), token,
                        "{\"childId\":" + childId + ",\"title\":\"带图\",\"fileIds\":[" + fileId + "]}"),
                "$.data.diaryId").longValue();

        callAuth(put("/api/families/" + familyId), token,
                "{\"name\":\"会消失的封面\",\"coverFileId\":" + fileId + "}");
        assertThat(JsonPath.<String>read(callAuth(get("/api/families/" + familyId), token, null),
                "$.data.coverUrl")).isNotNull();

        // 删日记 → 图变 recycled。封面读的是 status='normal'，所以这里就该空了：
        // 一张躺在回收站里、30 天后会被物理删掉的图，不适合继续当门面
        callAuth(delete("/api/families/" + familyId + "/diaries/" + diaryId), token, null);
        String afterDelete = callAuth(get("/api/families/" + familyId), token, null);
        assertThat(JsonPath.<String>read(afterDelete, "$.data.coverUrl")).isNull();
        // coverFileId 仍留着：文件可能在保留期内被恢复，恢复后封面自动回来
        assertThat(JsonPath.<Number>read(afterDelete, "$.data.coverFileId").longValue()).isEqualTo(fileId);

        callAuth(post("/api/families/" + familyId + "/diaries/" + diaryId + "/restore"), token, null);
        assertThat(JsonPath.<String>read(callAuth(get("/api/families/" + familyId), token, null),
                "$.data.coverUrl")).isNotNull();
    }

    @Test
    @DisplayName("权限：家长 403/3007，非成员 404/4004，详情里 canEdit=false")
    void onlyOwnerCanEdit() throws Exception {
        String owner = login("fp-owner-6", "13191000006");
        long familyId = createFamily(owner, "权限家");
        String parent = login("fp-parent-6", "13191000007");
        joinAsParent(familyId, userIdOf(parent));

        String asParent = callAuth(get("/api/families/" + familyId), parent, null);
        assertThat(JsonPath.<Boolean>read(asParent, "$.data.canEdit")).isFalse();
        assertThat(JsonPath.<String>read(asParent, "$.data.name")).isEqualTo("权限家");

        String denied = callExpect(put("/api/families/" + familyId), 403, parent,
                "{\"name\":\"家长改的\"}");
        assertThat(JsonPath.<Number>read(denied, "$.code").intValue()).isEqualTo(3007);

        String outsider = login("fp-outsider-6", "13191000008");
        String notMember = callExpect(put("/api/families/" + familyId), 404, outsider,
                "{\"name\":\"外人改的\"}");
        assertThat(JsonPath.<Number>read(notMember, "$.code").intValue()).isEqualTo(4004);
    }

    @Test
    @DisplayName("冷静期：详情仍可读但 canEdit=false，改名被 3012 拦")
    void frozenFamilyIsReadOnly() throws Exception {
        String token = login("fp-owner-7", "13191000009");
        long familyId = createFamily(token, "冷静期家");
        callAuth(post("/api/families/" + familyId + "/delete-request"), token,
                "{\"confirmName\":\"冷静期家\"}");

        String detail = callAuth(get("/api/families/" + familyId), token, null);
        assertThat(JsonPath.<String>read(detail, "$.data.status")).isEqualTo("frozen");
        assertThat(JsonPath.<Boolean>read(detail, "$.data.canEdit")).isFalse();

        String denied = callExpect(put("/api/families/" + familyId), 403, token,
                "{\"name\":\"改不了\"}");
        assertThat(JsonPath.<Number>read(denied, "$.code").intValue()).isEqualTo(3012);
    }

    @Test
    @DisplayName("名称校验：空白与超过 20 字都是 400/1005")
    void nameValidation() throws Exception {
        String token = login("fp-owner-8", "13191000010");
        long familyId = createFamily(token, "校验家");

        String blank = callExpect(put("/api/families/" + familyId), 400, token, "{\"name\":\"   \"}");
        assertThat(JsonPath.<Number>read(blank, "$.code").intValue()).isEqualTo(1005);

        String tooLong = callExpect(put("/api/families/" + familyId), 400, token,
                "{\"name\":\"" + "长".repeat(21) + "\"}");
        assertThat(JsonPath.<Number>read(tooLong, "$.code").intValue()).isEqualTo(1005);

        // 正好 20 字可以过：边界不是"19 就行"
        String ok = callAuth(put("/api/families/" + familyId), token,
                "{\"name\":\"" + "长".repeat(20) + "\"}");
        assertThat(JsonPath.<String>read(ok, "$.data.name")).hasSize(20);
    }

    @Test
    @DisplayName("敏感词：建家庭与改名都拦，去掉空格也拦，空词表=不过滤")
    void familyNameBannedWords() throws Exception {
        String token = login("fp-owner-bw", "13191000031");

        String blocked = callExpect(post("/api/families"), 400, token,
                "{\"name\":\"傻逼之家\"}");
        assertThat(JsonPath.<Number>read(blocked, "$.code").intValue()).isEqualTo(1041);

        long familyId = createFamily(token, "正常名字");
        String spaced = callExpect(put("/api/families/" + familyId), 400, token,
                "{\"name\":\"傻 逼 家\"}");
        assertThat(JsonPath.<Number>read(spaced, "$.code").intValue()).isEqualTo(1041);

        // 词表可以被运营清空：空串时不过滤，不硬编码在本地逻辑里
        jdbc.update("UPDATE system_config SET config_value = '' "
                + "WHERE config_key = 'family_name_banned_words'");
        String allowed = callAuth(put("/api/families/" + familyId), token,
                "{\"name\":\"傻逼之家\"}");
        assertThat(JsonPath.<String>read(allowed, "$.data.name")).isEqualTo("傻逼之家");
    }

    @Test
    @DisplayName("改名频率：每天一次 3019，只换封面不消耗次数，隔天可改")
    void renameOncePerDay() throws Exception {
        String token = login("fp-owner-rd", "13191000032");
        long familyId = createFamily(token, "改名家");

        String first = callAuth(put("/api/families/" + familyId), token, "{\"name\":\"第一次\"}");
        assertThat(JsonPath.<String>read(first, "$.data.name")).isEqualTo("第一次");
        Long changedAt = jdbc.queryForObject("SELECT name_changed_at FROM family WHERE id = ?",
                Long.class, familyId);
        assertThat(changedAt).isNotNull();

        // 同一天再改：3019，库里的名字也不变
        String denied = callExpect(put("/api/families/" + familyId), 403, token,
                "{\"name\":\"第二次\"}");
        assertThat(JsonPath.<Number>read(denied, "$.code").intValue()).isEqualTo(3019);
        assertThat(JsonPath.<String>read(callAuth(get("/api/families/" + familyId), token, null),
                "$.data.name")).isEqualTo("第一次");

        // 只换封面（带上当前名字）不该被改名频率拦住
        long fileId = uploadId(familyId, token);
        String cover = callAuth(put("/api/families/" + familyId), token,
                "{\"name\":\"第一次\",\"coverFileId\":" + fileId + "}");
        assertThat(JsonPath.<Number>read(cover, "$.data.coverFileId").longValue()).isEqualTo(fileId);
        assertThat(jdbc.queryForObject("SELECT name_changed_at FROM family WHERE id = ?",
                Long.class, familyId)).isEqualTo(changedAt);

        // 把改名时间挪到昨天（东八区），第二天就能再改
        long yesterday = System.currentTimeMillis() - 24 * 60 * 60 * 1000;
        jdbc.update("UPDATE family SET name_changed_at = ? WHERE id = ?", yesterday, familyId);
        String nextDay = callAuth(put("/api/families/" + familyId), token, "{\"name\":\"第二天\"}");
        assertThat(JsonPath.<String>read(nextDay, "$.data.name")).isEqualTo("第二天");
    }

    @Test
    @DisplayName("昵称敏感词：与家庭名称共用词表，命中 400/1043，空串昵称 400/1033")
    void nicknameBannedWords() throws Exception {
        String token = login("fp-nick-bw", "13191000033");

        String blocked = callExpect(put("/api/me"), 400, token, "{\"nickname\":\"傻逼\"}");
        assertThat(JsonPath.<Number>read(blocked, "$.code").intValue()).isEqualTo(1043);

        // 去空白后仍拦：和家庭名称同一套归一规则
        String spaced = callExpect(put("/api/me"), 400, token, "{\"nickname\":\"傻 逼\"}");
        assertThat(JsonPath.<Number>read(spaced, "$.code").intValue()).isEqualTo(1043);

        String empty = callExpect(put("/api/me"), 400, token, "{\"nickname\":\"   \"}");
        assertThat(JsonPath.<Number>read(empty, "$.code").intValue()).isEqualTo(1033);

        String ok = callAuth(put("/api/me"), token, "{\"nickname\":\"朵朵妈妈\"}");
        assertThat(JsonPath.<String>read(ok, "$.data.nickname")).isEqualTo("朵朵妈妈");
    }

    // ------------------------------------------------------------------ 工具

    private long uploadId(long familyId, String token) throws Exception {
        MockMultipartFile part = new MockMultipartFile("file", "cover.png", "image/png", png(4, 3));
        String body = mvc.perform(multipart("/api/families/" + familyId + "/files/images").file(part)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        return JsonPath.<Number>read(body, "$.data.fileId").longValue();
    }

    private static byte[] png(int width, int height) throws Exception {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(image, "png", out);
        return out.toByteArray();
    }
}
