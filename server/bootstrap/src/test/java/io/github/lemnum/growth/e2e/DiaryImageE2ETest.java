package io.github.lemnum.growth.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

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
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mock.web.MockMultipartFile;

/**
 * 图片上传 + 发布时绑定。
 *
 * <p>两类断言刻意分开写：
 * <ul>
 *   <li><b>上传</b>只关心"进来的字节是什么"——格式靠魔数判、大小靠服务端算、权限先于接收</li>
 *   <li><b>绑定</b>只关心"这张图能不能给这个人用"——不存在/别人家/别人传/已被抢走，四种都必须是 1017</li>
 * </ul>
 *
 * <p><b>关于 multipart 大小上限没在这里测</b>：MockMvc 用的是它自己的
 * {@code MockMultipartHttpServletRequest}，容器级的 {@code max-file-size} 根本不生效，
 * 写了也是测自己。容器那道返回 1016 的映射只能在真起服务时验证。
 */
class DiaryImageE2ETest extends E2eSupport {

    @Value("${app.file.root}")
    private String fileRoot;

    // ------------------------------------------------------------------ 上传

    @Test
    @DisplayName("上传：返回 fileId/url/宽高，且文件真的落盘")
    void uploadStoresFileAndReadsDimensions() throws Exception {
        String token = login("mock:openid-img-upload", "13610001111");
        long familyId = createFamily(token, "有图的家");

        byte[] png = png(3, 2);
        String body = upload(familyId, token, png, "a.png", 200);

        long fileId = JsonPath.<Number>read(body, "$.data.fileId").longValue();
        String url = JsonPath.read(body, "$.data.url");
        assertThat(fileId).isPositive();
        assertThat(url).startsWith("/files/").endsWith(".png");
        // 宽高来自服务端读图，不是前端声明
        assertThat(JsonPath.<Number>read(body, "$.data.width").intValue()).isEqualTo(3);
        assertThat(JsonPath.<Number>read(body, "$.data.height").intValue()).isEqualTo(2);
        assertThat(JsonPath.<String>read(body, "$.data.mime")).isEqualTo("image/png");
        assertThat(JsonPath.<Number>read(body, "$.data.size").longValue()).isEqualTo(png.length);

        // 落盘位置 = url 去掉 /files/ 前缀，挂在 app.file.root 下
        Path stored = Paths.get(fileRoot).resolve(url.substring("/files/".length()));
        assertThat(Files.exists(stored)).as("文件应落在 %s", stored).isTrue();
        assertThat(Files.size(stored)).isEqualTo(png.length);

        // 库里是"孤儿"：还没被任何日记认领
        assertThat(jdbc.queryForObject("SELECT biz_id FROM file_asset WHERE id = ?", Long.class, fileId)).isNull();
        assertThat(jdbc.queryForObject("SELECT status FROM file_asset WHERE id = ?", String.class, fileId))
                .isEqualTo("normal");
    }

    @Test
    @DisplayName("上传：不是图片就是 1015，不认文件名与 Content-Type")
    void uploadRejectsNonImage() throws Exception {
        String token = login("mock:openid-img-fake", "13610002222");
        long familyId = createFamily(token, "假装是图的家");

        // 客户端声明成 image/png、文件名也叫 .png —— 服务端只认魔数
        String body = upload(familyId, token, "<?php echo 1; ?> not an image".getBytes(StandardCharsets.UTF_8),
                "shell.png", 400);
        assertThat(JsonPath.<Integer>read(body, "$.code")).isEqualTo(1015);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM file_asset WHERE family_id = ?", Integer.class, familyId))
                .isZero();
    }

    @Test
    @DisplayName("上传：超过上限是 1016，且不落库")
    void uploadRejectsOversize() throws Exception {
        String token = login("mock:openid-img-big", "13610003333");
        long familyId = createFamily(token, "大图的家");

        // 测试配置把上限压到 2MB。头部是合法 PNG 魔数，所以这里考的是"大小"而不是"格式"
        byte[] tooBig = new byte[3 * 1024 * 1024];
        System.arraycopy(png(1, 1), 0, tooBig, 0, 8);

        String body = upload(familyId, token, tooBig, "big.png", 400);
        assertThat(JsonPath.<Integer>read(body, "$.code")).isEqualTo(1016);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM file_asset WHERE family_id = ?", Integer.class, familyId))
                .isZero();
    }

    @Test
    @DisplayName("上传：没有发日记权限的人传不了（否则就是免费图床）")
    void uploadRequiresPostPermission() throws Exception {
        String ownerToken = login("mock:openid-img-owner", "13610004444");
        long familyId = createFamily(ownerToken, "关掉发帖的家");
        String parentToken = login("mock:openid-img-parent", "13610005555");
        joinAsParent(familyId, userIdOf(parentToken));

        jdbc.update("UPDATE family_role_permission SET allow = 0 "
                + "WHERE family_id = ? AND role_code = 'parent' AND perm_code = 'diary.post'", familyId);

        String body = upload(familyId, parentToken, png(2, 2), "a.png", 403);
        assertThat(JsonPath.<Integer>read(body, "$.code")).isEqualTo(3007);
    }

    // ------------------------------------------------------------------ 发布绑定

    @Test
    @DisplayName("发布：fileIds 按顺序绑定，详情带 images，时间轴带首图")
    void postBindsImagesAndReturnsThem() throws Exception {
        String token = login("mock:openid-img-post", "13610006666");
        long familyId = createFamily(token, "带图日记的家");
        long childId = addChild(familyId, token, "米粒");

        long first = uploadId(familyId, token, png(3, 2));
        long second = uploadId(familyId, token, png(5, 4));

        long diaryId = postWithImages(familyId, token, childId, "两张图", List.of(first, second));

        String detail = callAuth(get("/api/families/" + familyId + "/diaries/" + diaryId), token, null);
        assertThat(JsonPath.<Number>read(detail, "$.data.imageCount").intValue()).isEqualTo(2);
        assertThat(JsonPath.<Number>read(detail, "$.data.images.length()").intValue()).isEqualTo(2);
        assertThat(JsonPath.<Number>read(detail, "$.data.images[0].fileId").longValue()).isEqualTo(first);
        assertThat(JsonPath.<Number>read(detail, "$.data.images[1].fileId").longValue()).isEqualTo(second);
        // 顺序 = 选图顺序，不是 id 顺序
        assertThat(JsonPath.<Number>read(detail, "$.data.images[0].sortNo").intValue()).isZero();
        assertThat(JsonPath.<Number>read(detail, "$.data.images[1].sortNo").intValue()).isEqualTo(1);
        // 宽高从 file_asset 冗余过来，详情页排版不用再问一次文件表
        assertThat(JsonPath.<Number>read(detail, "$.data.images[0].width").intValue()).isEqualTo(3);
        assertThat(JsonPath.<Number>read(detail, "$.data.images[1].height").intValue()).isEqualTo(4);

        String timeline = callAuth(get("/api/families/" + familyId + "/diaries?childId=" + childId), token, null);
        assertThat(JsonPath.<Number>read(timeline, "$.data[0].imageCount").intValue()).isEqualTo(2);
        assertThat(JsonPath.<String>read(timeline, "$.data[0].coverUrl"))
                .isEqualTo(JsonPath.<String>read(detail, "$.data.images[0].url"));

        // 绑完之后两张图不再是孤儿，也不允许被别的日记再用
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM diary_image WHERE diary_id = ?", Integer.class, diaryId))
                .isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT biz_id FROM file_asset WHERE id = ?", Long.class, first))
                .isEqualTo(diaryId);
    }

    @Test
    @DisplayName("发布：同一张图不能被两条日记引用（1017，整条日记回滚）")
    void postRejectsReusedImage() throws Exception {
        String token = login("mock:openid-img-reuse", "13610007777");
        long familyId = createFamily(token, "复用图的家");
        long childId = addChild(familyId, token, "小满");
        long fileId = uploadId(familyId, token, png(2, 2));

        postWithImages(familyId, token, childId, "第一次", List.of(fileId));

        String body = callExpect(post("/api/families/" + familyId + "/diaries"), 400, token,
                "{\"childId\":" + childId + ",\"title\":\"第二次\",\"fileIds\":[" + fileId + "]}");
        assertThat(JsonPath.<Integer>read(body, "$.code")).isEqualTo(1017);

        // 事务回滚：不能留下一条 title=第二次 的日记
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM diary WHERE child_id = ?", Integer.class, childId))
                .isEqualTo(1);
    }

    @Test
    @DisplayName("发布：不能用别人上传的图（1017）")
    void postRejectsImageUploadedByOther() throws Exception {
        String ownerToken = login("mock:openid-img-a", "13610008888");
        long familyId = createFamily(ownerToken, "两个人传图的家");
        long childId = addChild(familyId, ownerToken, "豆豆");
        String parentToken = login("mock:openid-img-b", "13610009999");
        joinAsParent(familyId, userIdOf(parentToken));

        // 家长在同一个家庭里传图，创建者也不能拿它发日记：绑定条件里带了 uploader_id
        long parentFile = uploadId(familyId, parentToken, png(2, 2));

        String body = callExpect(post("/api/families/" + familyId + "/diaries"), 400, ownerToken,
                "{\"childId\":" + childId + ",\"title\":\"借图\",\"fileIds\":[" + parentFile + "]}");
        assertThat(JsonPath.<Integer>read(body, "$.code")).isEqualTo(1017);
    }

    @Test
    @DisplayName("发布：超过 9 张 1011，重复 1018，参数非法 1000")
    void postValidatesImageList() throws Exception {
        String token = login("mock:openid-img-limit", "13610001010");
        long familyId = createFamily(token, "图太多的家");
        long childId = addChild(familyId, token, "七喜");

        String tooMany = callExpect(post("/api/families/" + familyId + "/diaries"), 400, token,
                "{\"childId\":" + childId + ",\"title\":\"十张\",\"fileIds\":[1,2,3,4,5,6,7,8,9,10]}");
        assertThat(JsonPath.<Integer>read(tooMany, "$.code")).isEqualTo(1011);

        String duplicated = callExpect(post("/api/families/" + familyId + "/diaries"), 400, token,
                "{\"childId\":" + childId + ",\"title\":\"重复\",\"fileIds\":[7,7]}");
        assertThat(JsonPath.<Integer>read(duplicated, "$.code")).isEqualTo(1018);

        String invalid = callExpect(post("/api/families/" + familyId + "/diaries"), 400, token,
                "{\"childId\":" + childId + ",\"title\":\"非法\",\"fileIds\":[0]}");
        assertThat(JsonPath.<Integer>read(invalid, "$.code")).isEqualTo(1000);
    }

    @Test
    @DisplayName("发布：只有图没有文字也是合法的一条")
    void postAcceptsImageOnly() throws Exception {
        String token = login("mock:openid-img-only", "13610001112");
        long familyId = createFamily(token, "只发图的家");
        long childId = addChild(familyId, token, "果果");
        long fileId = uploadId(familyId, token, png(4, 4));

        long diaryId = postWithImages(familyId, token, childId, null, List.of(fileId));
        String detail = callAuth(get("/api/families/" + familyId + "/diaries/" + diaryId), token, null);
        assertThat(JsonPath.<Number>read(detail, "$.data.imageCount").intValue()).isEqualTo(1);
        assertThat((Object) JsonPath.read(detail, "$.data.title")).isNull();
    }

    @Test
    @DisplayName("删除日记：图跟着进回收站但**不删盘**（留着恢复的余地）")
    void deleteKeepsImages() throws Exception {
        String token = login("mock:openid-img-delete", "13610001113");
        long familyId = createFamily(token, "删日记的家");
        long childId = addChild(familyId, token, "豆芽");
        long fileId = uploadId(familyId, token, png(2, 2));
        long diaryId = postWithImages(familyId, token, childId, "会被删", List.of(fileId));

        callAuth(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .delete("/api/families/" + familyId + "/diaries/" + diaryId), token, null);
        callExpect(get("/api/families/" + familyId + "/diaries/" + diaryId), 404, token, null);

        // 日记行还在（deleted_seq=id），图标成 recycled 但文件留在盘上。
        // 真删要等 purge_at 到期（RecycleBinE2ETest 覆盖），在这里删盘就等于"恢复回来缺图"
        assertThat(jdbc.queryForObject("SELECT deleted_seq FROM diary WHERE id = ?", Long.class, diaryId))
                .isEqualTo(diaryId);
        assertThat(jdbc.queryForObject("SELECT status FROM file_asset WHERE id = ?", String.class, fileId))
                .isEqualTo("recycled");
        assertThat(jdbc.queryForObject("SELECT purge_at FROM file_asset WHERE id = ?", Long.class, fileId))
                .as("与日记同一份到期时刻，差一天就会恢复出图全裂的记录").isNotNull();
    }

    @Test
    @DisplayName("上传：part 名写错是 1000，而不是 500")
    void uploadRejectsWrongPartName() throws Exception {
        String token = login("mock:openid-img-part", "13610001114");
        long familyId = createFamily(token, "part 写错的家");

        // 前端把 wx.uploadFile 的 name 写成 image：必须能一眼看出是字段名的问题
        MockMultipartFile part = new MockMultipartFile("image", "a.png", "image/png", png(2, 2));
        String body = mvc.perform(multipart("/api/families/" + familyId + "/files/images").file(part)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isBadRequest())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(JsonPath.<Integer>read(body, "$.code")).isEqualTo(1000);
    }

    // ------------------------------------------------------------------ 工具

    private String upload(long familyId, String token, byte[] content, String filename, int expectStatus)
            throws Exception {
        MockMultipartFile part = new MockMultipartFile("file", filename, "image/png", content);
        var request = multipart("/api/families/" + familyId + "/files/images").file(part)
                .header("Authorization", "Bearer " + token);
        return mvc.perform(request).andExpect(status().is(expectStatus))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
    }

    private long uploadId(long familyId, String token, byte[] png) throws Exception {
        return JsonPath.<Number>read(upload(familyId, token, png, "img.png", 200), "$.data.fileId").longValue();
    }

    private long postWithImages(long familyId, String token, long childId,
                                String title, List<Long> fileIds) throws Exception {
        String body = "{\"childId\":" + childId
                + (title == null ? "" : ",\"title\":\"" + title + "\"")
                + ",\"fileIds\":" + fileIds + "}";
        return JsonPath.<Number>read(callAuth(post("/api/families/" + familyId + "/diaries"), token, body),
                "$.data.diaryId").longValue();
    }

    /** 造一张真图：宽高由这里决定，断言才能写死具体数字（比硬编码 base64 可读）。 */
    private static byte[] png(int width, int height) throws Exception {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(image, "png", out);
        return out.toByteArray();
    }
}
