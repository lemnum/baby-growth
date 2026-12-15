package io.github.lemnum.growth.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.github.lemnum.growth.application.file.OrphanFileCleaner;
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
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mock.web.MockMultipartFile;

/**
 * 孤儿图片清理。
 *
 * <p>断言集中在三件事上，因为这三件各有各的错法：
 * <ol>
 *   <li><b>该清的清了</b>：状态变 {@code recycled}，盘上文件真的没了（只改库不删盘 = 磁盘继续涨）</li>
 *   <li><b>不该清的一个没动</b>：没过期的、已经被日记绑定的（这条错了就是删掉正在用的图）</li>
 *   <li><b>清完就真的不能用了</b>：拿回收过的 {@code fileId} 发日记必须是 1017</li>
 * </ol>
 *
 * <p>时间靠直接改 {@code created_at} 造，不 mock 时钟：过期判定读的就是这一列，
 * 改列比换时钟更贴近线上（线上也是靠真实时间流逝把行推过保留期的）。
 */
class OrphanCleanupE2ETest extends E2eSupport {

    private static final long HOUR = 60L * 60 * 1000;

    @Value("${app.file.root}")
    private String fileRoot;

    @Autowired
    private OrphanFileCleaner cleaner;

    @Autowired
    private FileStore files;

    // ------------------------------------------------------------------ 正文

    @Test
    @DisplayName("超过保留期未绑定：标 recycled、删盘、之后不能再发日记")
    void expiredOrphanIsRecycledAndUnusable() throws Exception {
        String token = login("mock:openid-orphan-expire", "13520001111");
        long familyId = createFamily(token, "孤儿清理的家");
        Uploaded uploaded = upload(familyId, token);

        Path stored = storedPath(uploaded.fileId());
        assertThat(Files.exists(stored)).as("上传后就该在盘上").isTrue();

        age(uploaded.fileId(), 25 * HOUR);
        OrphanFileCleaner.Result result = cleaner.cleanup();

        assertThat(result.recycled()).as("本轮至少清掉这一张").isGreaterThanOrEqualTo(1);
        assertThat(statusOf(uploaded.fileId())).isEqualTo("recycled");
        assertThat(recycledAtOf(uploaded.fileId())).isNotNull();
        // 只改库不删盘等于没清，磁盘该涨还是涨
        assertThat(Files.exists(stored)).as("盘上文件必须删掉").isFalse();

        // 回收之后这张图就是"无效"，前端应弹"请重新选择"
        String body = callExpect(post("/api/families/" + familyId + "/diaries"), 400, token,
                "{\"childId\":" + addChild(familyId, token, "宝宝")
                        + ",\"title\":\"用过期图\",\"fileIds\":[" + uploaded.fileId() + "]}");
        assertThat(JsonPath.<Integer>read(body, "$.code")).isEqualTo(1017);
    }

    @Test
    @DisplayName("还没到保留期：不动它（用户可能只是写一半去接电话了）")
    void freshOrphanIsKept() throws Exception {
        String token = login("mock:openid-orphan-fresh", "13520002222");
        long familyId = createFamily(token, "新鲜孤儿的家");
        Uploaded uploaded = upload(familyId, token);

        age(uploaded.fileId(), 23 * HOUR);
        cleaner.cleanup();

        assertThat(statusOf(uploaded.fileId())).isEqualTo("normal");
        assertThat(recycledAtOf(uploaded.fileId())).isNull();
        assertThat(Files.exists(storedPath(uploaded.fileId()))).isTrue();
    }

    @Test
    @DisplayName("已经被日记绑定的老图：多老都不清（biz_id 非空就是不在候选里）")
    void boundAssetSurvivesRegardlessOfAge() throws Exception {
        String token = login("mock:openid-orphan-bound", "13520003333");
        long familyId = createFamily(token, "已绑定的家");
        long childId = addChild(familyId, token, "宝宝");
        Uploaded uploaded = upload(familyId, token);

        long diaryId = JsonPath.<Number>read(callAuth(post("/api/families/" + familyId + "/diaries"), token,
                "{\"childId\":" + childId + ",\"title\":\"绑了图\",\"fileIds\":[" + uploaded.fileId() + "]}"),
                "$.data.diaryId").longValue();
        assertThat(diaryId).isPositive();

        // 把这张图推到一个"早就该过期"的年龄——它已经不属于孤儿了
        age(uploaded.fileId(), 100 * HOUR);
        cleaner.cleanup();

        assertThat(statusOf(uploaded.fileId())).isEqualTo("normal");
        assertThat(Files.exists(storedPath(uploaded.fileId()))).isTrue();

        // 详情页的图还在，不是"库说正常、盘上没了"
        String detail = callAuth(get("/api/families/" + familyId + "/diaries/" + diaryId), token, null);
        assertThat(JsonPath.<List<String>>read(detail, "$.data.images[*].url")).hasSize(1);
    }

    @Test
    @DisplayName("宝宝头像/背景引用的图：没绑 biz_id 也不清（直接上传后存档案的场景）")
    void childProfileAssetSurvivesRegardlessOfAge() throws Exception {
        String token = login("mock:openid-orphan-profile", "13520007777");
        long familyId = createFamily(token, "头像背景的家");
        long childId = addChild(familyId, token, "宝宝");
        Uploaded avatar = upload(familyId, token);
        Uploaded background = upload(familyId, token);

        callAuth(put("/api/families/" + familyId + "/children/" + childId), token,
                "{\"name\":\"宝宝\",\"gender\":\"female\",\"birthday\":\"2025-06-01\","
                        + "\"avatarFileId\":" + avatar.fileId()
                        + ",\"backgroundFileId\":" + background.fileId() + "}");

        age(avatar.fileId(), 100 * HOUR);
        age(background.fileId(), 100 * HOUR);
        cleaner.cleanup();

        assertThat(statusOf(avatar.fileId())).isEqualTo("normal");
        assertThat(statusOf(background.fileId())).isEqualTo("normal");
        assertThat(Files.exists(storedPath(avatar.fileId()))).isTrue();
        assertThat(Files.exists(storedPath(background.fileId()))).isTrue();
        // CAS 同样要挡住：扫到候选之后用户才保存头像，也不能把刚存上的图删掉
        assertThat(files.recycleOrphan(avatar.fileId(), System.currentTimeMillis())).isFalse();
    }

    @Test
    @DisplayName("家庭封面引用的图：直接上传后存封面，没绑 biz_id 也不清")
    void familyCoverAssetSurvivesRegardlessOfAge() throws Exception {
        String token = login("mock:openid-orphan-cover", "13520008888");
        long familyId = createFamily(token, "封面直传的家");
        Uploaded cover = upload(familyId, token);

        callAuth(put("/api/families/" + familyId), token,
                "{\"name\":\"封面直传的家\",\"coverFileId\":" + cover.fileId() + "}");

        age(cover.fileId(), 100 * HOUR);
        cleaner.cleanup();

        assertThat(statusOf(cover.fileId())).isEqualTo("normal");
        assertThat(Files.exists(storedPath(cover.fileId()))).isTrue();
        assertThat(files.recycleOrphan(cover.fileId(), System.currentTimeMillis())).isFalse();
    }

    @Test
    @DisplayName("重复清理：第二次不会重复处理同一张（recycled_at 不被刷新）")
    void secondRunIsIdempotent() throws Exception {
        String token = login("mock:openid-orphan-twice", "13520004444");
        long familyId = createFamily(token, "跑两遍的家");
        Uploaded uploaded = upload(familyId, token);

        age(uploaded.fileId(), 25 * HOUR);
        cleaner.cleanup();
        Long firstRecycledAt = recycledAtOf(uploaded.fileId());
        assertThat(firstRecycledAt).isNotNull();

        cleaner.cleanup();

        // 第二次只可能走"补删盘"分支，不该改状态、不该刷新时间戳
        assertThat(statusOf(uploaded.fileId())).isEqualTo("recycled");
        assertThat(recycledAtOf(uploaded.fileId())).isEqualTo(firstRecycledAt);
    }

    @Test
    @DisplayName("标记成功但盘没删掉：下一轮补删（进程被杀/磁盘满的残留）")
    void retryDeletesFileThatSurvived() throws Exception {
        String token = login("mock:openid-orphan-retry", "13520005555");
        long familyId = createFamily(token, "补删盘的家");
        Uploaded uploaded = upload(familyId, token);
        Path stored = storedPath(uploaded.fileId());
        assertThat(Files.exists(stored)).isTrue();

        // 手工模拟"上一轮 CAS 成功、删盘失败"：状态已是 recycled，盘上文件还躺着
        jdbc.update("UPDATE file_asset SET status = 'recycled', recycled_at = ? WHERE id = ?",
                System.currentTimeMillis(), uploaded.fileId());

        cleaner.cleanup();

        assertThat(Files.exists(stored)).as("补删盘必须把它收掉").isFalse();
        assertThat(statusOf(uploaded.fileId())).isEqualTo("recycled");
    }

    @Test
    @DisplayName("CAS：已绑定的行调 recycleOrphan 必须返回 false，调用方拿不到删盘许可")
    void recycleRefusesBoundRow() throws Exception {
        String token = login("mock:openid-orphan-cas", "13520006666");
        long familyId = createFamily(token, "CAS 的家");
        long childId = addChild(familyId, token, "宝宝");
        Uploaded uploaded = upload(familyId, token);

        callAuth(post("/api/families/" + familyId + "/diaries"), token,
                "{\"childId\":" + childId + ",\"title\":\"先绑再清\",\"fileIds\":[" + uploaded.fileId() + "]}");

        // 这就是"扫描到候选 → 用户正好发布 → 清理任务动手"那条时序的落点。
        // 返回 true 就意味着这条日记的图会被删掉，且没有任何接口能修
        boolean recycled = files.recycleOrphan(uploaded.fileId(), System.currentTimeMillis());

        assertThat(recycled).as("已绑定的图不能被回收").isFalse();
        assertThat(statusOf(uploaded.fileId())).isEqualTo("normal");
        assertThat(Files.exists(storedPath(uploaded.fileId()))).isTrue();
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

    /** 把上传时间往前推，模拟"这张图躺了很久"。 */
    private void age(long fileId, long millis) {
        jdbc.update("UPDATE file_asset SET created_at = ? WHERE id = ?",
                System.currentTimeMillis() - millis, fileId);
    }

    private String statusOf(long fileId) {
        return jdbc.queryForObject("SELECT status FROM file_asset WHERE id = ?", String.class, fileId);
    }

    private Long recycledAtOf(long fileId) {
        return jdbc.queryForObject("SELECT recycled_at FROM file_asset WHERE id = ?", Long.class, fileId);
    }

    /** 盘上位置从库里读 path 再拼 root，不靠 URL 反推（URL 是接口层的事）。 */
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
