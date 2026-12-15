package io.github.lemnum.growth.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.github.lemnum.growth.application.file.RecycleBinPurger;
import io.github.lemnum.growth.application.model.Views.PurgeCandidate;
import io.github.lemnum.growth.application.port.FileStore;
import com.jayway.jsonpath.JsonPath;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mock.web.MockMultipartFile;

/**
 * 回收站：删除 → 最近删除 → 恢复 → 到期物理清理。
 *
 * <p>四件事各有一个必错的点，测试就按这四点写：
 * <ol>
 *   <li><b>删除不碰磁盘</b>：只改状态。删盘就等于"恢复回来的日记缺图"</li>
 *   <li><b>日记与图片同一份 {@code purge_at}</b>：各算一次会出现"日记能恢复、图已经没了"</li>
 *   <li><b>到期不可恢复</b>：列表不显示、恢复接口 400/1019，不是 500 也不是"恢复出来一条空记录"</li>
 *   <li><b>清理认领后再删盘</b>：扫到候选之后被恢复的，一个字节都不许删</li>
 * </ol>
 *
 * <p>时间靠改 {@code purge_at} 造，不 mock 时钟：到期判定读的就是这一列（同
 * {@link OrphanCleanupE2ETest} 的理由）。
 */
class RecycleBinE2ETest extends E2eSupport {

    private static final long DAY = 24L * 60 * 60 * 1000;

    @Value("${app.file.root}")
    private String fileRoot;

    @Autowired
    private RecycleBinPurger purger;

    @Autowired
    private FileStore files;

    // ------------------------------------------------------------------ 删除 → 回收站

    @Test
    @DisplayName("删除：日记与图片一起进回收站，同一份 purge_at，盘上文件还在")
    void deleteMovesDiaryAndImagesToBin() throws Exception {
        String token = login("mock:openid-bin-delete", "13530001111");
        long familyId = createFamily(token, "回收站的家");
        long childId = addChild(familyId, token, "朵朵");
        Uploaded image = upload(familyId, token);
        long diaryId = postImageDiary(familyId, token, childId, "带图的", image.fileId());

        String deleted = callAuth(delete("/api/families/" + familyId + "/diaries/" + diaryId),
                token, null);
        long purgeAt = JsonPath.<Number>read(deleted, "$.data.purgeAt").longValue();
        assertThat(JsonPath.<Number>read(deleted, "$.data.remainingDays").intValue())
                .as("提示语里的天数来自服务端，不写死 30").isEqualTo(30);

        // 删除不碰磁盘：文件要留到到期，否则恢复回来就是缺图的记录
        assertThat(Files.exists(storedPath(image.fileId()))).as("删除时不许删盘").isTrue();
        assertThat(fileStatus(image.fileId())).isEqualTo("recycled");

        // 日记与图片的到期时刻必须一模一样，差一天就会出现"日记能恢复、图没了"
        assertThat(diaryPurgeAt(diaryId)).isEqualTo(purgeAt);
        assertThat(filePurgeAt(image.fileId())).isEqualTo(purgeAt);
        assertThat(purgeAt).isBetween(System.currentTimeMillis() + 29 * DAY,
                System.currentTimeMillis() + 31 * DAY);

        // 时间轴与详情同时消失
        String timeline = callAuth(get("/api/families/" + familyId + "/diaries?childId=" + childId),
                token, null);
        assertThat(JsonPath.<List<String>>read(timeline, "$.data[*].title")).isEmpty();
        String gone = callExpect(get("/api/families/" + familyId + "/diaries/" + diaryId), 404, token, null);
        assertThat(JsonPath.<Integer>read(gone, "$.code")).isEqualTo(4006);

        // 回收站里能看到，缩略图仍可渲染（recycled 的图文件还在盘上，只排除 purged）
        String bin = callAuth(get("/api/families/" + familyId + "/diaries/deleted"), token, null);
        assertThat(JsonPath.<List<String>>read(bin, "$.data[*].title")).containsExactly("带图的");
        assertThat(JsonPath.<Boolean>read(bin, "$.data[0].canRestore")).isTrue();
        assertThat(JsonPath.<Boolean>read(bin, "$.data[0].mine")).isTrue();
        assertThat(JsonPath.<String>read(bin, "$.data[0].coverUrl")).isNotBlank();
        assertThat(JsonPath.<Number>read(bin, "$.data[0].deletedByUserId").longValue()).isPositive();
    }

    // ------------------------------------------------------------------ 恢复

    @Test
    @DisplayName("恢复：回到时间轴、图片回到 normal、删除痕迹清空，重复恢复 404")
    void restoreBringsEverythingBack() throws Exception {
        String token = login("mock:openid-bin-restore", "13530002222");
        long familyId = createFamily(token, "恢复的家");
        long childId = addChild(familyId, token, "果果");
        Uploaded image = upload(familyId, token);
        long diaryId = postImageDiary(familyId, token, childId, "恢复我", image.fileId());

        callAuth(delete("/api/families/" + familyId + "/diaries/" + diaryId), token, null);

        String restored = callAuth(post("/api/families/" + familyId + "/diaries/" + diaryId + "/restore"),
                token, null);
        assertThat(JsonPath.<List<Integer>>read(restored, "$.data.missingImages")).isEmpty();
        assertThat(JsonPath.<Number>read(restored, "$.data.imageCount").intValue()).isEqualTo(1);

        assertThat(diaryDeletedSeq(diaryId)).isZero();
        assertThat(jdbc.queryForObject("SELECT deleted_at FROM diary WHERE id = ?", Long.class, diaryId))
                .isNull();
        assertThat(jdbc.queryForObject("SELECT purge_at FROM diary WHERE id = ?", Long.class, diaryId))
                .as("恢复后不能再留着到期时刻，否则下一轮清理会把它扫出来").isNull();
        assertThat(fileStatus(image.fileId())).isEqualTo("normal");
        assertThat(filePurgeAt(image.fileId())).isNull();
        assertThat(jdbc.queryForObject("SELECT recycled_at FROM file_asset WHERE id = ?",
                Long.class, image.fileId())).isNull();

        String timeline = callAuth(get("/api/families/" + familyId + "/diaries?childId=" + childId),
                token, null);
        assertThat(JsonPath.<List<String>>read(timeline, "$.data[*].title")).containsExactly("恢复我");

        String detail = callAuth(get("/api/families/" + familyId + "/diaries/" + diaryId), token, null);
        assertThat(JsonPath.<List<String>>read(detail, "$.data.images[*].url")).hasSize(1);

        String bin = callAuth(get("/api/families/" + familyId + "/diaries/deleted"), token, null);
        assertThat(JsonPath.<List<String>>read(bin, "$.data[*].title")).isEmpty();

        // 再点一次恢复：这条已经不在回收站里了
        String again = callExpect(post("/api/families/" + familyId + "/diaries/" + diaryId + "/restore"),
                404, token, null);
        assertThat(JsonPath.<Integer>read(again, "$.code")).isEqualTo(4006);
    }

    // ------------------------------------------------------------------ 可见范围与权限

    @Test
    @DisplayName("回收站可见范围：家长只看自己写的/自己删的，创建者看全部但逐条算 canRestore")
    void binScopeFollowsDeletePermission() throws Exception {
        String ownerToken = login("mock:openid-bin-scope-owner", "13530003333");
        long familyId = createFamily(ownerToken, "范围的家");
        long childId = addChild(familyId, ownerToken, "大宝");

        String authorToken = login("mock:openid-bin-scope-author", "13530004444");
        joinAsParent(familyId, userIdOf(authorToken));
        long byAuthor = postImageDiary(familyId, authorToken, childId, "家长删的", null);
        long byOwner = postImageDiary(familyId, ownerToken, childId, "创建者删的", null);

        // 各自删自己的：作者删自己那条，创建者删自己那条
        callAuth(delete("/api/families/" + familyId + "/diaries/" + byAuthor), authorToken, null);
        callAuth(delete("/api/families/" + familyId + "/diaries/" + byOwner), ownerToken, null);

        // 另一个家长什么都看不到：既不是作者也不是删除者
        String otherToken = login("mock:openid-bin-scope-other", "13530005555");
        joinAsParent(familyId, userIdOf(otherToken));
        String otherBin = callAuth(get("/api/families/" + familyId + "/diaries/deleted"), otherToken, null);
        assertThat(JsonPath.<List<String>>read(otherBin, "$.data[*].title")).isEmpty();

        // 作者只看到自己那条
        String authorBin = callAuth(get("/api/families/" + familyId + "/diaries/deleted"), authorToken, null);
        assertThat(JsonPath.<List<String>>read(authorBin, "$.data[*].title")).containsExactly("家长删的");
        assertThat(JsonPath.<Boolean>read(authorBin, "$.data[0].canRestore")).isTrue();

        // 创建者看全部；"家长删的那条"能恢复（删的权限他也有），但 mine=false
        String ownerBin = callAuth(get("/api/families/" + familyId + "/diaries/deleted"), ownerToken, null);
        assertThat(JsonPath.<List<String>>read(ownerBin, "$.data[*].title"))
                .containsExactlyInAnyOrder("家长删的", "创建者删的");
        assertThat(JsonPath.<List<Boolean>>read(ownerBin, "$.data[*].canRestore"))
                .containsOnly(true);

        // 恢复权限与删除严格对称：另一个家长点恢复必须 403，不是"恢复成功"
        String forbidden = callExpect(post("/api/families/" + familyId + "/diaries/" + byAuthor + "/restore"),
                403, otherToken, null);
        assertThat(JsonPath.<Integer>read(forbidden, "$.code")).isEqualTo(3007);
        assertThat(diaryDeletedSeq(byAuthor)).as("403 之后记录必须还在回收站").isEqualTo(byAuthor);

        // 非成员连回收站的门都进不去（4004，不是空列表）
        String strangerToken = login("mock:openid-bin-scope-stranger", "13530006666");
        String stranger = callExpect(get("/api/families/" + familyId + "/diaries/deleted"),
                404, strangerToken, null);
        assertThat(JsonPath.<Integer>read(stranger, "$.code")).isEqualTo(4004);
    }

    // ------------------------------------------------------------------ 到期

    @Test
    @DisplayName("到期：列表不显示，恢复返回 400/1019（不是 500，也不是恢复出一条空记录）")
    void expiredRecordIsInvisibleAndNotRestorable() throws Exception {
        String token = login("mock:openid-bin-expired", "13530007777");
        long familyId = createFamily(token, "到期的家");
        long childId = addChild(familyId, token, "宝宝");
        Uploaded image = upload(familyId, token);
        long diaryId = postImageDiary(familyId, token, childId, "过期了", image.fileId());

        callAuth(delete("/api/families/" + familyId + "/diaries/" + diaryId), token, null);
        expire(diaryId, image.fileId());

        String bin = callAuth(get("/api/families/" + familyId + "/diaries/deleted"), token, null);
        assertThat(JsonPath.<List<String>>read(bin, "$.data[*].title"))
                .as("过期的记录留在列表里就是一个点了报错的死按钮").isEmpty();

        String expired = callExpect(post("/api/families/" + familyId + "/diaries/" + diaryId + "/restore"),
                400, token, null);
        assertThat(JsonPath.<Integer>read(expired, "$.code")).isEqualTo(1019);
        assertThat(diaryDeletedSeq(diaryId)).isEqualTo(diaryId);
    }

    @Test
    @DisplayName("保留期下限：配置改成 1 天也只按 7 天算（回收站的意义是隔几天还能救）")
    void retentionHasFloor() throws Exception {
        jdbc.update("UPDATE system_config SET config_value = '1' WHERE config_key = 'file_retention_days'");
        String token = login("mock:openid-bin-floor", "13530008888");
        long familyId = createFamily(token, "下限的家");
        long childId = addChild(familyId, token, "宝宝");
        long diaryId = postImageDiary(familyId, token, childId, "一天", null);

        String deleted = callAuth(delete("/api/families/" + familyId + "/diaries/" + diaryId), token, null);
        assertThat(JsonPath.<Number>read(deleted, "$.data.remainingDays").intValue()).isEqualTo(7);
    }

    // ------------------------------------------------------------------ 到期物理清理

    @Test
    @DisplayName("清理：删盘 + 标 purged；扫描后被恢复的那张一个字节都不能删")
    void purgeDeletesFilesButSkipsRestored() throws Exception {
        String token = login("mock:openid-bin-purge", "13530009999");
        long familyId = createFamily(token, "清理的家");
        long childId = addChild(familyId, token, "宝宝");

        Uploaded doomed = upload(familyId, token);
        long doomedDiary = postImageDiary(familyId, token, childId, "该删的", doomed.fileId());
        Uploaded rescued = upload(familyId, token);
        long rescuedDiary = postImageDiary(familyId, token, childId, "要救的", rescued.fileId());

        callAuth(delete("/api/families/" + familyId + "/diaries/" + doomedDiary), token, null);
        callAuth(delete("/api/families/" + familyId + "/diaries/" + rescuedDiary), token, null);
        expireFile(doomed.fileId());
        expireFile(rescued.fileId());

        // 先把候选"扫"出来，模拟清理任务已经拿到这一批快照
        long scanAt = System.currentTimeMillis();
        assertThat(files.findPurgeCandidates(scanAt, 500))
                .extracting(PurgeCandidate::id)
                .contains(doomed.fileId(), rescued.fileId());

        // 然后用户点恢复（日记本身还没到期）：图回 normal
        callAuth(post("/api/families/" + familyId + "/diaries/" + rescuedDiary + "/restore"), token, null);

        // 这就是"清理扫到候选 → 用户正好点恢复 → 清理动手"那条时序的落点。
        // 返回 true 就意味着刚恢复的那张图会被删掉，且没有任何接口能修
        assertThat(files.markPurged(rescued.fileId(), System.currentTimeMillis()))
                .as("扫描后被恢复的图不能被认领").isFalse();
        // 没被恢复的那张留给清理任务自己认领——它才该被删
        RecycleBinPurger.Result result = purger.purge();
        assertThat(result.purged()).isGreaterThanOrEqualTo(1);

        assertThat(fileStatus(doomed.fileId())).isEqualTo("purged");
        assertThat(Files.exists(storedPath(doomed.fileId()))).as("到期就该真删").isFalse();

        assertThat(fileStatus(rescued.fileId())).isEqualTo("normal");
        assertThat(Files.exists(storedPath(rescued.fileId()))).as("恢复过的图不许删").isTrue();

        // 清理完之后：这条日记的图还在，详情照常
        String detail = callAuth(get("/api/families/" + familyId + "/diaries/" + rescuedDiary), token, null);
        assertThat(JsonPath.<List<String>>read(detail, "$.data.images[*].url")).hasSize(1);
    }

    @Test
    @DisplayName("纯图日记的图全被清理后：恢复 403/3009 并回滚，不留一条空记录")
    void pureImageDiaryWithAllImagesPurgedCannotRestore() throws Exception {
        String token = login("mock:openid-bin-empty", "13530000001");
        long familyId = createFamily(token, "空记录的家");
        long childId = addChild(familyId, token, "宝宝");
        Uploaded image = upload(familyId, token);
        long diaryId = postImageDiary(familyId, token, childId, null, image.fileId());

        callAuth(delete("/api/families/" + familyId + "/diaries/" + diaryId), token, null);
        // 正常路径下日记与图同一份 purge_at，不会出现"图没了、日记还能恢复"。
        // 这里只让图过期，是为了逼出那条兜底分支：状态一旦漂移，宁可不恢复，也不留空记录
        expireFile(image.fileId());
        purger.purge();
        assertThat(fileStatus(image.fileId())).isEqualTo("purged");

        String rejected = callExpect(post("/api/families/" + familyId + "/diaries/" + diaryId + "/restore"),
                403, token, null);
        assertThat(JsonPath.<Integer>read(rejected, "$.code")).isEqualTo(3009);

        // 抛在事务里：日记行没被恢复，图片状态也没被改回去（half-恢复 = 图全裂的记录）
        assertThat(diaryDeletedSeq(diaryId)).isEqualTo(diaryId);
        assertThat(fileStatus(image.fileId())).isEqualTo("purged");
    }

    @Test
    @DisplayName("没到期的记录不会被清理任务碰（回收站得真的能救）")
    void purgeLeavesUnexpiredAlone() throws Exception {
        String token = login("mock:openid-bin-unexpired", "13530000002");
        long familyId = createFamily(token, "没到期的家");
        long childId = addChild(familyId, token, "宝宝");
        Uploaded image = upload(familyId, token);
        long diaryId = postImageDiary(familyId, token, childId, "还没到期", image.fileId());

        callAuth(delete("/api/families/" + familyId + "/diaries/" + diaryId), token, null);

        purger.purge();

        assertThat(fileStatus(image.fileId())).isEqualTo("recycled");
        assertThat(Files.exists(storedPath(image.fileId()))).isTrue();

        // 还能恢复——这正是"删除不碰磁盘"换来的
        String restored = callAuth(post("/api/families/" + familyId + "/diaries/" + diaryId + "/restore"),
                token, null);
        assertThat(JsonPath.<Number>read(restored, "$.data.imageCount").intValue()).isEqualTo(1);
        assertThat(Files.exists(storedPath(image.fileId()))).isTrue();
    }

    // ------------------------------------------------------------------ 清空回收站

    @Test
    @DisplayName("清空回收站：记录立刻消失且不可恢复，图片被清理任务删盘，活着的日记不受影响")
    void emptyRecycleBin() throws Exception {
        String token = login("mock:openid-bin-clear", "13530000003");
        long familyId = createFamily(token, "清空的家");
        long childId = addChild(familyId, token, "宝宝");

        Uploaded dead = upload(familyId, token);
        long deadDiary = postImageDiary(familyId, token, childId, "要清掉的", dead.fileId());
        Uploaded alive = upload(familyId, token);
        long aliveDiary = postImageDiary(familyId, token, childId, "留着的", alive.fileId());
        callAuth(delete("/api/families/" + familyId + "/diaries/" + deadDiary), token, null);

        String emptied = callAuth(delete("/api/families/" + familyId + "/diaries/deleted"), token, null);
        assertThat(JsonPath.<Number>read(emptied, "$.data.diaries").intValue()).isEqualTo(1);
        assertThat(JsonPath.<Number>read(emptied, "$.data.files").intValue()).isEqualTo(1);

        // 列表立刻空了：过滤条件是 purge_at > now，这里被拉到此刻
        String list = callAuth(get("/api/families/" + familyId + "/diaries/deleted"), token, null);
        assertThat(JsonPath.<List<?>>read(list, "$.data")).isEmpty();

        // 恢复接口也立刻拒绝——语义上已经是"永久删除"，不是"列表里藏起来了"。
        // 走的是"已超过恢复期限"（1019）而不是 4006：这条记录确实还在回收站里，
        // 只是到期了，提示文案要能说清是哪种情况
        String rejected = callExpect(
                post("/api/families/" + familyId + "/diaries/" + deadDiary + "/restore"), 400, token, null);
        assertThat(JsonPath.<Integer>read(rejected, "$.code")).isEqualTo(1019);

        // 盘上文件此刻还在，交给清理任务；跑一轮后真的没了
        assertThat(fileStatus(dead.fileId())).isEqualTo("recycled");
        purger.purge();
        assertThat(fileStatus(dead.fileId())).isEqualTo("purged");
        assertThat(Files.exists(storedPath(dead.fileId()))).isFalse();

        // 活着的日记的图一个字节都不该动：清空回收站不能牵连 normal
        assertThat(fileStatus(alive.fileId())).isEqualTo("normal");
        assertThat(Files.exists(storedPath(alive.fileId()))).isTrue();
        String detail = callAuth(get("/api/families/" + familyId + "/diaries/" + aliveDiary), token, null);
        assertThat(JsonPath.<List<String>>read(detail, "$.data.images[*].url")).hasSize(1);
    }

    @Test
    @DisplayName("清空回收站：只有创建者能做，家长 403/3007；空回收站是 0 不是错")
    void emptyRecycleBinIsOwnerOnly() throws Exception {
        String owner = login("mock:openid-bin-clear-owner", "13530000004");
        long familyId = createFamily(owner, "清空权限家");
        long childId = addChild(familyId, owner, "宝宝");
        String parent = login("mock:openid-bin-clear-parent", "13530000005");
        joinAsParent(familyId, userIdOf(parent));

        String denied = callExpect(delete("/api/families/" + familyId + "/diaries/deleted"), 403, parent, null);
        assertThat(JsonPath.<Integer>read(denied, "$.code")).isEqualTo(3007);
        assertThat(JsonPath.<String>read(denied, "$.message")).contains("清空回收站");

        // 空回收站：0 条也是 200，不是 404——"本来就是空的"不该让前端报错
        String empty = callAuth(delete("/api/families/" + familyId + "/diaries/deleted"), owner, null);
        assertThat(JsonPath.<Number>read(empty, "$.data.diaries").intValue()).isZero();
        assertThat(JsonPath.<Number>read(empty, "$.data.files").intValue()).isZero();

        // 非成员 404/4004：与其它家庭级接口同一口径，不泄漏"这个家庭存在"
        String outsider = login("mock:openid-bin-clear-out", "13530000006");
        String notMember = callExpect(delete("/api/families/" + familyId + "/diaries/deleted"),
                404, outsider, null);
        assertThat(JsonPath.<Integer>read(notMember, "$.code")).isEqualTo(4004);

        // 冷静期里不能清空（3012）：只读期只允许看
        callAuth(post("/api/families/" + familyId + "/delete-request"), owner,
                "{\"confirmName\":\"清空权限家\"}");
        String frozen = callExpect(delete("/api/families/" + familyId + "/diaries/deleted"), 403, owner, null);
        assertThat(JsonPath.<Integer>read(frozen, "$.code")).isEqualTo(3012);
    }

    @AfterEach
    void resetRetentionConfig() {
        // file_retention_days 是全局配置，改过的用例要还原，否则后面的用例少 29 天
        jdbc.update("UPDATE system_config SET config_value = '30' WHERE config_key = 'file_retention_days'");
    }

    // ------------------------------------------------------------------ 工具

    private record Uploaded(long fileId) {
    }

    private Uploaded upload(long familyId, String token) throws Exception {
        MockMultipartFile part = new MockMultipartFile("file", "a.png", "image/png", png());
        String body = mvc.perform(multipart("/api/families/" + familyId + "/files/images").file(part)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        return new Uploaded(JsonPath.<Number>read(body, "$.data.fileId").longValue());
    }

    /** {@code title} 传 null 就是纯图日记（1008 只在"没文字也没图"时才抛）。 */
    private long postImageDiary(long familyId, String token, long childId,
                                String title, Long fileId) throws Exception {
        String body = "{\"childId\":" + childId
                + (title == null ? "" : ",\"title\":\"" + title + "\"")
                + (fileId == null ? "" : ",\"fileIds\":[" + fileId + "]") + "}";
        return JsonPath.<Number>read(callAuth(post("/api/families/" + familyId + "/diaries"), token, body),
                "$.data.diaryId").longValue();
    }

    /** 把日记与它的图一起推到"早就该清"的状态：到期判定读的就是这两列。 */
    private void expire(long diaryId, long fileId) {
        long past = System.currentTimeMillis() - DAY;
        jdbc.update("UPDATE diary SET purge_at = ? WHERE id = ?", past, diaryId);
        expireFile(fileId);
    }

    private void expireFile(long fileId) {
        jdbc.update("UPDATE file_asset SET purge_at = ? WHERE id = ?",
                System.currentTimeMillis() - DAY, fileId);
    }

    private long diaryDeletedSeq(long diaryId) {
        return jdbc.queryForObject("SELECT deleted_seq FROM diary WHERE id = ?", Long.class, diaryId);
    }

    private Long diaryPurgeAt(long diaryId) {
        return jdbc.queryForObject("SELECT purge_at FROM diary WHERE id = ?", Long.class, diaryId);
    }

    private String fileStatus(long fileId) {
        return jdbc.queryForObject("SELECT status FROM file_asset WHERE id = ?", String.class, fileId);
    }

    private Long filePurgeAt(long fileId) {
        return jdbc.queryForObject("SELECT purge_at FROM file_asset WHERE id = ?", Long.class, fileId);
    }

    private Path storedPath(long fileId) {
        String path = jdbc.queryForObject("SELECT path FROM file_asset WHERE id = ?", String.class, fileId);
        return Paths.get(fileRoot).resolve(path);
    }

    private static byte[] png() throws Exception {
        BufferedImage image = new BufferedImage(4, 3, BufferedImage.TYPE_INT_RGB);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(image, "png", out);
        return out.toByteArray();
    }
}
