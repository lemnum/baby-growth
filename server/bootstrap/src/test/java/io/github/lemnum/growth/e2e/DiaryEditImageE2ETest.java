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
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;

/**
 * 编辑换图。
 *
 * <p>换图是"整组替换"：只有一组图，没有中间态。这里盯的是三条容易写错的地方：
 * <ul>
 *   <li><b>不传 {@code fileIds} 时图片必须原样留着</b>——老客户端只发标题正文，
 *       把它当成"清空图片"会让人在改错别字时丢掉九张图</li>
 *   <li><b>被移走的图要解绑</b>（{@code biz_id = NULL}）：不解绑它既不挂在任何日记上、
 *       也不会被孤儿清理选中，是一份永远占盘又没人看得见的文件</li>
 *   <li><b>换图失败要整笔回滚</b>：图数对不上的记录没有任何接口能修</li>
 * </ul>
 */
class DiaryEditImageE2ETest extends E2eSupport {

    @Test
    @DisplayName("换图：新图绑上、旧图解绑、张数与顺序都跟着变，审核重新走一轮")
    void replaceImagesSwapsBinding() throws Exception {
        String token = login("mock:openid-editimg-swap", "13610020001");
        long familyId = createFamily(token, "换图的家");
        long childId = addChild(familyId, token, "豆豆");

        long first = uploadId(familyId, token, png(3, 2));
        long second = uploadId(familyId, token, png(4, 4));
        long diaryId = postWithImages(familyId, token, childId, "两张图", List.of(first, second));
        awaitAuditLandedIfPassMode(diaryId);

        long replacement = uploadId(familyId, token, png(6, 5));

        String body = callAuth(put("/api/families/" + familyId + "/diaries/" + diaryId), token,
                "{\"title\":\"换成一张\",\"content\":\"正文\",\"fileIds\":[" + replacement + "]}");
        assertThat(JsonPath.<Number>read(body, "$.data.imageCount").intValue()).isEqualTo(1);
        assertThat(JsonPath.<Number>read(body, "$.data.images.length()").intValue()).isEqualTo(1);
        assertThat(JsonPath.<Number>read(body, "$.data.images[0].fileId").longValue()).isEqualTo(replacement);
        // 新图刚上传就是待审，换上之后整条记录跟着回到待审（家人看不到新版）
        assertThat(JsonPath.<String>read(body, "$.data.auditStatus")).isEqualTo("auditing");
        assertThat(JsonPath.<Number>read(body, "$.data.editCount").intValue()).isEqualTo(1);

        // 旧图被解绑：不挂在任何日记上，等孤儿清理收走（不是 recycled，也不是 purged）
        assertThat(jdbc.queryForObject("SELECT biz_id FROM file_asset WHERE id = ?", Long.class, first)).isNull();
        assertThat(jdbc.queryForObject("SELECT biz_id FROM file_asset WHERE id = ?", Long.class, second)).isNull();
        assertThat(jdbc.queryForObject("SELECT status FROM file_asset WHERE id = ?", String.class, first))
                .isEqualTo("normal");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM diary_image WHERE diary_id = ?", Integer.class, diaryId))
                .isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT sort_no FROM diary_image WHERE diary_id = ?", Integer.class, diaryId))
                .isZero();
        assertThat(jdbc.queryForObject("SELECT biz_id FROM file_asset WHERE id = ?", Long.class, replacement))
                .isEqualTo(diaryId);

        // 新图审完，整条记录回到可见
        awaitDiaryAudit(diaryId, "pass", 5000);
        String detail = callAuth(get("/api/families/" + familyId + "/diaries/" + diaryId), token, null);
        assertThat(JsonPath.<String>read(detail, "$.data.auditStatus")).isEqualTo("pass");
        assertThat(JsonPath.<Number>read(detail, "$.data.images[0].fileId").longValue()).isEqualTo(replacement);
    }

    @Test
    @DisplayName("只改文字：不传 fileIds 时图片原样留着（老客户端的契约）")
    void textOnlyEditKeepsImages() throws Exception {
        String token = login("mock:openid-editimg-keep", "13610020002");
        long familyId = createFamily(token, "不换图的家");
        long childId = addChild(familyId, token, "米粒");

        long first = uploadId(familyId, token, png(2, 2));
        long second = uploadId(familyId, token, png(3, 3));
        long diaryId = postWithImages(familyId, token, childId, "原标题", List.of(first, second));
        awaitAuditLandedIfPassMode(diaryId);

        String body = callAuth(put("/api/families/" + familyId + "/diaries/" + diaryId), token,
                "{\"title\":\"改个错别字\",\"content\":\"正文\"}");
        assertThat(JsonPath.<Number>read(body, "$.data.imageCount").intValue()).isEqualTo(2);
        assertThat(JsonPath.<Number>read(body, "$.data.images.length()").intValue()).isEqualTo(2);
        assertThat(JsonPath.<Number>read(body, "$.data.images[0].fileId").longValue()).isEqualTo(first);
        assertThat(JsonPath.<Number>read(body, "$.data.images[1].fileId").longValue()).isEqualTo(second);
        assertThat(jdbc.queryForObject("SELECT biz_id FROM file_asset WHERE id = ?", Long.class, second))
                .isEqualTo(diaryId);
    }

    @Test
    @DisplayName("整组顺序：换图时数组顺序就是展示顺序，不是按 fileId 排")
    void replaceHonoursArrayOrder() throws Exception {
        String token = login("mock:openid-editimg-order", "13610020003");
        long familyId = createFamily(token, "排好序的家");
        long childId = addChild(familyId, token, "安安");

        long first = uploadId(familyId, token, png(2, 2));
        long second = uploadId(familyId, token, png(3, 3));
        long diaryId = postWithImages(familyId, token, childId, "两张", List.of(first, second));
        awaitAuditLandedIfPassMode(diaryId);

        // 只调换顺序：两张图的 file_asset 一行都没动，但 sort_no 必须跟着变
        String body = callAuth(put("/api/families/" + familyId + "/diaries/" + diaryId), token,
                "{\"title\":\"两张\",\"content\":\"正文\",\"fileIds\":[" + second + "," + first + "]}");
        assertThat(JsonPath.<Number>read(body, "$.data.images[0].fileId").longValue()).isEqualTo(second);
        assertThat(JsonPath.<Number>read(body, "$.data.images[0].sortNo").intValue()).isZero();
        assertThat(JsonPath.<Number>read(body, "$.data.images[1].fileId").longValue()).isEqualTo(first);
    }

    @Test
    @DisplayName("删光图片：传空数组才清空，全空则 1008")
    void emptyArrayClearsImages() throws Exception {
        String token = login("mock:openid-editimg-clear", "13610020004");
        long familyId = createFamily(token, "清空图的家");
        long childId = addChild(familyId, token, "小满");
        long fileId = uploadId(familyId, token, png(2, 2));
        long diaryId = postWithImages(familyId, token, childId, null, List.of(fileId));
        awaitAuditLandedIfPassMode(diaryId);

        // 纯图日记把图删光、文字也空 → 1008，不留一条什么都没有的记录
        String empty = callExpect(put("/api/families/" + familyId + "/diaries/" + diaryId), 400, token,
                "{\"title\":\"\",\"content\":\"\",\"fileIds\":[]}");
        assertThat(JsonPath.<Integer>read(empty, "$.code")).isEqualTo(1008);

        // 有文字就能全删图
        String body = callAuth(put("/api/families/" + familyId + "/diaries/" + diaryId), token,
                "{\"title\":\"只剩文字\",\"content\":\"图不要了\",\"fileIds\":[]}");
        assertThat(JsonPath.<Number>read(body, "$.data.imageCount").intValue()).isZero();
        assertThat(JsonPath.<Number>read(body, "$.data.images.length()").intValue()).isZero();
        assertThat(jdbc.queryForObject("SELECT biz_id FROM file_asset WHERE id = ?", Long.class, fileId)).isNull();
    }

    @Test
    @DisplayName("换图失败整笔回滚：拿别的日记的图是 1017，原图画一张不少")
    void replaceRollsBackOnForeignImage() throws Exception {
        String token = login("mock:openid-editimg-foreign", "13610020005");
        long familyId = createFamily(token, "抢图的家");
        long childId = addChild(familyId, token, "七喜");

        long mine = uploadId(familyId, token, png(2, 2));
        long diaryA = postWithImages(familyId, token, childId, "第一条", List.of(mine));
        awaitAuditLandedIfPassMode(diaryA);

        long other = uploadId(familyId, token, png(3, 3));
        long diaryB = postWithImages(familyId, token, childId, "第二条", List.of(other));
        awaitAuditLandedIfPassMode(diaryB);

        // mine 已经属于 diaryA，diaryB 想把它换过来 → 1017
        String body = callExpect(put("/api/families/" + familyId + "/diaries/" + diaryB), 400, token,
                "{\"title\":\"抢过来\",\"content\":\"正文\",\"fileIds\":[" + mine + "]}");
        assertThat(JsonPath.<Integer>read(body, "$.code")).isEqualTo(1017);
        // 连 updateContent 那一步一起回滚：标题没被改写，B 的图也没动
        assertThat(jdbc.queryForObject("SELECT title FROM diary WHERE id = ?", String.class, diaryB))
                .isEqualTo("第二条");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM diary_image WHERE diary_id = ?", Integer.class, diaryB))
                .isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT biz_id FROM file_asset WHERE id = ?", Long.class, mine))
                .isEqualTo(diaryA);
    }

    // ------------------------------------------------------------------ 工具

    private long uploadId(long familyId, String token, byte[] png) throws Exception {
        MockMultipartFile part = new MockMultipartFile("file", "img.png", "image/png", png);
        String body = mvc.perform(multipart("/api/families/" + familyId + "/files/images").file(part)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        return JsonPath.<Number>read(body, "$.data.fileId").longValue();
    }

    private long postWithImages(long familyId, String token, long childId,
                                String title, List<Long> fileIds) throws Exception {
        String body = "{\"childId\":" + childId
                + (title == null ? "" : ",\"title\":\"" + title + "\"")
                + ",\"fileIds\":" + fileIds + "}";
        return JsonPath.<Number>read(callAuth(post("/api/families/" + familyId + "/diaries"), token, body),
                "$.data.diaryId").longValue();
    }

    private static byte[] png(int width, int height) throws Exception {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(image, "png", out);
        return out.toByteArray();
    }
}
