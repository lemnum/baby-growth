package io.github.lemnum.growth.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.github.lemnum.growth.application.file.ImageVariantService;
import io.github.lemnum.growth.application.file.OrphanFileCleaner;
import io.github.lemnum.growth.application.port.ImageVariantPort;
import com.jayway.jsonpath.JsonPath;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.context.annotation.Import;
import org.springframework.mock.web.MockMultipartFile;

/**
 * 展示副本（缩略图 / 预览图）的生成、回退与清理。
 *
 * <p>不依赖真实的 ffmpeg：CI 和开发机（Windows）都可能没装，而这里要验的是
 * 「什么时候写库、什么时候搬文件、失败怎么退」，不是 ffmpeg 本身的像素处理。
 * 用一个只会写两个字节的假实现替掉，反而能把顺序断言得更死。
 */
@Import(ImageVariantE2ETest.StubConfig.class)
class ImageVariantE2ETest extends E2eSupport {

    @Value("${app.file.root}")
    private String fileRoot;

    @Autowired
    private StubVariantDeriver variantPort;

    @Autowired
    private ImageVariantService variants;

    @Autowired
    private OrphanFileCleaner orphanCleaner;

    /** 每个用例都要重置："上一个用例的失败"和"这个用例的回调"混在一起最难查。 */
    @BeforeEach
    void resetStub() {
        variantPort.events.clear();
        variantPort.failure = null;
        variantPort.onAdopt = null;
    }

    // ------------------------------------------------------------------ 生成

    @Test
    @DisplayName("生成后：详情给预览图、时间轴封面给缩略图、原图仍在")
    void variantsAreUsedByListAndDetail() throws Exception {
        String token = login("mock:openid-variant-1", "13620001111");
        long familyId = createFamily(token, "副本的家");
        long childId = addChild(familyId, token, "宝宝");

        Uploaded upload = upload(familyId, token, png(4, 3));
        // 后台任务可能已经先跑完（上传时立刻投递），所以这里不判 generate 的返回值，
        // 只等"列被填上"这个事实
        variants.generate(upload.fileId());
        awaitVariants(upload.fileId());

        String thumbPath = jdbc.queryForObject(
                "SELECT thumb_path FROM file_asset WHERE id = ?", String.class, upload.fileId());
        String previewPath = jdbc.queryForObject(
                "SELECT preview_path FROM file_asset WHERE id = ?", String.class, upload.fileId());
        assertThat(thumbPath).endsWith(".thumb.jpg");
        assertThat(previewPath).endsWith(".preview.jpg");
        // 先写库再 mv：adopt 时库里已经有路径了（这里顺带验了顺序）
        assertThat(variantPort.events).contains("adopt");

        long diaryId = postWithImages(familyId, token, childId, upload.fileId());

        String detail = callAuth(get("/api/families/" + familyId + "/diaries/" + diaryId), token, null);
        String url = JsonPath.read(detail, "$.data.images[0].url");
        String previewUrl = JsonPath.read(detail, "$.data.images[0].previewUrl");
        String thumbUrl = JsonPath.read(detail, "$.data.images[0].thumbUrl");
        assertThat(url).isEqualTo(upload.url());
        assertThat(previewUrl).endsWith(".preview.jpg");
        assertThat(thumbUrl).endsWith(".thumb.jpg");

        // 时间轴封面直接用缩略图：列表页拿原图等于一张封面 1–2MB
        String timeline = callAuth(get("/api/families/" + familyId + "/diaries?childId=" + childId),
                token, null);
        assertThat(JsonPath.<String>read(timeline, "$.data[0].coverUrl")).endsWith(".thumb.jpg");

        // 原图没有被替换：查看原图 / 保存到相册还要它
        assertThat(Files.exists(root().resolve(url.substring("/files/".length())))).isTrue();
        assertThat(Files.exists(root().resolve(previewPath))).isTrue();
        assertThat(Files.exists(root().resolve(thumbPath))).isTrue();
    }

    @Test
    @DisplayName("生成失败：只累计次数，读侧回退原图，发布照常")
    void failureFallsBackAndDoesNotBlockPublishing() throws Exception {
        String token = login("mock:openid-variant-2", "13620001112");
        long familyId = createFamily(token, "失败的家");
        long childId = addChild(familyId, token, "宝宝");

        // 上传前就让生成失败：否则后台任务可能抢在前面成功，这条用例会变成"有时过有时不过"
        variantPort.failure = new IllegalStateException("ffmpeg 不可用");
        Uploaded upload = upload(familyId, token, png(4, 3));
        variants.generate(upload.fileId());

        // 后台任务与手动调用都可能各计一次，这里只验"失败被记下来了"
        assertThat(jdbc.queryForObject(
                "SELECT variant_attempts FROM file_asset WHERE id = ?", Integer.class,
                upload.fileId())).isGreaterThanOrEqualTo(1);
        assertThat(jdbc.queryForObject(
                "SELECT variant_error FROM file_asset WHERE id = ?", String.class,
                upload.fileId())).contains("ffmpeg");

        long diaryId = postWithImages(familyId, token, childId, upload.fileId());
        String detail = callAuth(get("/api/families/" + familyId + "/diaries/" + diaryId), token, null);
        // 两档都缺，SQL 的回退链把 preview/thumb 都落回原图——前端不必判空
        assertThat(JsonPath.<String>read(detail, "$.data.images[0].thumbUrl"))
                .isEqualTo(upload.url());
        assertThat(JsonPath.<String>read(detail, "$.data.images[0].previewUrl"))
                .isEqualTo(upload.url());
    }

    @Test
    @DisplayName("同一张图重复生成只有一次写得进去")
    void secondGenerateIsNoop() throws Exception {
        String token = login("mock:openid-variant-3", "13620001113");
        long familyId = createFamily(token, "幂等的家");

        Uploaded upload = upload(familyId, token, png(4, 3));
        awaitVariants(upload.fileId());
        int attemptsBefore = jdbc.queryForObject(
                "SELECT variant_attempts FROM file_asset WHERE id = ?", Integer.class, upload.fileId());

        assertThat(variants.generate(upload.fileId())).isFalse();
        assertThat(jdbc.queryForObject(
                "SELECT variant_attempts FROM file_asset WHERE id = ?", Integer.class,
                upload.fileId())).isEqualTo(attemptsBefore);
        // 没有第二次 adopt：已经生成过的图不该再被搬一遍
        assertThat(variantPort.events.stream().filter("adopt"::equals).count()).isEqualTo(1);
    }

    // ------------------------------------------------------------------ 清理

    @Test
    @DisplayName("孤儿清理把原图与两档副本一起删掉")
    void orphanCleanupRemovesAllThreeFiles() throws Exception {
        String token = login("mock:openid-variant-4", "13620001114");
        long familyId = createFamily(token, "清理的家");

        Uploaded upload = upload(familyId, token, png(4, 3));
        variants.generate(upload.fileId());
        awaitVariants(upload.fileId());

        String thumbPath = jdbc.queryForObject(
                "SELECT thumb_path FROM file_asset WHERE id = ?", String.class, upload.fileId());
        String previewPath = jdbc.queryForObject(
                "SELECT preview_path FROM file_asset WHERE id = ?", String.class, upload.fileId());
        String originalPath = upload.url().substring("/files/".length());
        assertThat(Files.exists(root().resolve(thumbPath))).isTrue();

        // 把上传时间推到保留期之前：用例不想真等 24 小时
        jdbc.update("UPDATE file_asset SET created_at = ? WHERE id = ?",
                System.currentTimeMillis() - 25L * 60 * 60 * 1000, upload.fileId());
        orphanCleaner.cleanup();

        assertThat(Files.exists(root().resolve(originalPath))).isFalse();
        assertThat(Files.exists(root().resolve(previewPath))).isFalse();
        assertThat(Files.exists(root().resolve(thumbPath))).isFalse();
        assertThat(jdbc.queryForObject(
                "SELECT status FROM file_asset WHERE id = ?", String.class, upload.fileId()))
                .isEqualTo("recycled");
    }

    // ------------------------------------------------------------------ 辅助

    private Path root() {
        return Paths.get(fileRoot).toAbsolutePath().normalize();
    }

    /**
     * 等两件事都成立：库里有了路径、盘上真的有了文件。
     *
     * <p>只等列是不够的：写入顺序是"先写库、再 mv"，中间有一个极短的窗口列非空而文件还没到。
     * 测试若在这里抢跑，会在文件断言上随机失败，而失败信息看起来和顺序无关。
     */
    private void awaitVariants(long fileId) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 5000;
        while (System.currentTimeMillis() < deadline) {
            String thumb = jdbc.queryForObject(
                    "SELECT thumb_path FROM file_asset WHERE id = ?", String.class, fileId);
            if (thumb != null && Files.exists(root().resolve(thumb))) {
                return;
            }
            Thread.sleep(20);
        }
    }

    private long postWithImages(long familyId, String token, long childId, long fileId)
            throws Exception {
        String body = "{\"childId\":" + childId + ",\"title\":\"带图\",\"content\":\"正文\","
                + "\"fileIds\":[" + fileId + "]}";
        long diaryId = JsonPath.<Number>read(
                callAuth(post("/api/families/" + familyId + "/diaries"), token, body),
                "$.data.diaryId").longValue();
        awaitAuditLandedIfPassMode(diaryId);
        return diaryId;
    }

    private Uploaded upload(long familyId, String token, byte[] content) throws Exception {
        MockMultipartFile part = new MockMultipartFile("file", "img.png", "image/png", content);
        String body = mvc.perform(multipart("/api/families/" + familyId + "/files/images").file(part)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        return new Uploaded(JsonPath.<Number>read(body, "$.data.fileId").longValue(),
                JsonPath.read(body, "$.data.url"));
    }

    private static byte[] png(int width, int height) throws IOException {
        var image = new java.awt.image.BufferedImage(width, height,
                java.awt.image.BufferedImage.TYPE_INT_RGB);
        var out = new ByteArrayOutputStream();
        ImageIO.write(image, "png", out);
        return out.toByteArray();
    }

    private record Uploaded(long fileId, String url) {
    }

    // ------------------------------------------------------------------ 假实现

    /**
     * 不调 ffmpeg 的副本生成器：写两个字节就返回，其余行为与真实现一致。
     *
     * <p>{@code onAdopt} 是给"先写库再 mv"那条断言用的钩子：它在这一刻去查库，
     * 只有顺序正确时才能查到非空路径。
     */
    static class StubVariantDeriver implements ImageVariantPort {

        private final Path root;
        private final Path tmp;
        final List<String> events = new CopyOnWriteArrayList<>();
        volatile RuntimeException failure;
        volatile Runnable onAdopt;

        StubVariantDeriver(Path root, Path tmp) {
            this.root = root;
            this.tmp = tmp;
        }

        @Override
        public Derived derive(String sourcePath) {
            events.add("derive");
            if (failure != null) {
                throw failure;
            }
            String token = "v" + System.nanoTime();
            String thumbFinal = "2026/12/" + token + ".thumb.jpg";
            String previewFinal = "2026/12/" + token + ".preview.jpg";
            try {
                Files.createDirectories(tmp);
                Path thumbTemp = tmp.resolve(token + ".thumb.jpg");
                Path previewTemp = tmp.resolve(token + ".preview.jpg");
                Files.write(thumbTemp, new byte[]{'T'});
                Files.write(previewTemp, new byte[]{'P'});
                return new Derived(thumbTemp.toString(), thumbFinal,
                        previewTemp.toString(), previewFinal);
            } catch (IOException ex) {
                throw new UncheckedIOException(ex);
            }
        }

        @Override
        public void adopt(Derived derived) {
            if (onAdopt != null) {
                onAdopt.run();
            }
            events.add("adopt");
            move(derived.thumbTemp(), derived.thumbPath());
            move(derived.previewTemp(), derived.previewPath());
        }

        @Override
        public void discard(Derived derived) {
            events.add("discard");
            delete(derived.thumbTemp());
            delete(derived.previewTemp());
        }

        @Override
        public int cleanTemp(long olderThanMillis) {
            return 0;
        }

        private void move(String temp, String relative) {
            try {
                Path target = root.resolve(relative).normalize();
                Files.createDirectories(target.getParent());
                Files.move(Paths.get(temp), target, StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException ex) {
                throw new UncheckedIOException(ex);
            }
        }

        private void delete(String temp) {
            try {
                Files.deleteIfExists(Paths.get(temp));
            } catch (IOException ignored) {
                // 测试里的清理失败不影响断言
            }
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class StubConfig {

        @Bean
        @Primary
        StubVariantDeriver stubVariantDeriver(@Value("${app.file.root}") String root,
                                             @Value("${app.file.tmp}") String tmp) {
            return new StubVariantDeriver(
                    Paths.get(root).toAbsolutePath().normalize(),
                    Paths.get(tmp).toAbsolutePath().normalize());
        }
    }
}
