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
import javax.imageio.ImageIO;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;

/**
 * 时间轴卡片的互动摘要：{@code likedByMe} / {@code likerLabels} / {@code myRelation}。
 *
 * <p>首页新增的图文卡片布局要在每条记录上直接画"爸爸、妈妈"和点赞按钮，这三个字段必须与
 * 真实的点赞、家庭称谓同源：
 * <ol>
 *   <li>点赞人身份取家庭称谓（爸爸 / 妈妈），不是昵称也不是角色档位；</li>
 *   <li>没设称谓回落到昵称，都没有才显示"家人"；</li>
 *   <li>{@code likedByMe} 只反映当前查看者，别人赞过不能把我的红心点亮；</li>
 *   <li>取消点赞后身份串里要去掉这个人，计数同步减一。</li>
 * </ol>
 *
 * <p>手机号独占 {@code 1319200xxx} 段。
 */
class DiaryCardInteractionE2ETest extends E2eSupport {

    private static String timelineUrl(long familyId, long childId) {
        return "/api/families/" + familyId + "/diaries?childId=" + childId;
    }

    @Test
    @DisplayName("时间轴卡片带出点赞态、点赞人身份（称谓）与自己的称谓，取消后同步移除")
    void timelineCardCarriesLikeSummary() throws Exception {
        String owner = login("mock:openid-card-like-owner", "13192000001");
        long familyId = createFamily(owner, "卡片互动的家");
        long childId = addChild(familyId, owner, "果果");

        String parent = login("mock:openid-card-like-parent", "13192000002");
        long parentUserId = userIdOf(parent);
        joinAsParent(familyId, parentUserId);

        long ownerMemberId = jdbc.queryForObject(
                "SELECT owner_member_id FROM family WHERE id = ?", Long.class, familyId);
        long parentMemberId = jdbc.queryForObject(
                "SELECT id FROM family_member WHERE family_id = ? AND user_id = ? AND deleted_seq = 0",
                Long.class, familyId, parentUserId);
        String childBase = "/api/families/" + familyId + "/children/" + childId;
        callAuth(put(childBase + "/relations/" + ownerMemberId), owner, "{\"relation\":\"妈妈\"}");
        callAuth(put(childBase + "/relations/" + parentMemberId), owner, "{\"relation\":\"爸爸\"}");

        long diaryId = postDiaryId(familyId, owner, childId, "第一次翻身", null);
        String likeUrl = "/api/families/" + familyId + "/diaries/" + diaryId + "/like";

        // 没人赞过：空心、空身份串；myRelation 是查看者自己的称谓
        String before = callAuth(get(timelineUrl(familyId, childId)), parent, null);
        assertThat(JsonPath.<Boolean>read(before, "$.data[0].likedByMe")).isFalse();
        assertThat(JsonPath.<String>read(before, "$.data[0].likerLabels")).isEmpty();
        assertThat(JsonPath.<String>read(before, "$.data[0].myRelation")).isEqualTo("爸爸");

        // 妈妈先赞、爸爸后赞：身份串按点赞时间升序
        callAuth(post(likeUrl), owner, null);
        callAuth(post(likeUrl), parent, null);

        String ownerView = callAuth(get(timelineUrl(familyId, childId)), owner, null);
        assertThat(JsonPath.<Boolean>read(ownerView, "$.data[0].likedByMe")).isTrue();
        assertThat(JsonPath.<String>read(ownerView, "$.data[0].likerLabels")).isEqualTo("妈妈、爸爸");
        assertThat(JsonPath.<String>read(ownerView, "$.data[0].myRelation")).isEqualTo("妈妈");
        assertThat(JsonPath.<Number>read(ownerView, "$.data[0].likeCount").intValue()).isEqualTo(2);

        String parentView = callAuth(get(timelineUrl(familyId, childId)), parent, null);
        assertThat(JsonPath.<Boolean>read(parentView, "$.data[0].likedByMe")).isTrue();
        assertThat(JsonPath.<String>read(parentView, "$.data[0].likerLabels")).isEqualTo("妈妈、爸爸");
        assertThat(JsonPath.<String>read(parentView, "$.data[0].myRelation")).isEqualTo("爸爸");

        // 妈妈取消：身份串里去掉妈妈，爸爸仍是已赞
        callAuth(delete(likeUrl), owner, null);
        String afterUnlike = callAuth(get(timelineUrl(familyId, childId)), parent, null);
        assertThat(JsonPath.<Boolean>read(afterUnlike, "$.data[0].likedByMe")).isTrue();
        assertThat(JsonPath.<String>read(afterUnlike, "$.data[0].likerLabels")).isEqualTo("爸爸");
        assertThat(JsonPath.<Number>read(afterUnlike, "$.data[0].likeCount").intValue()).isEqualTo(1);

        // 作者视角：自己已经取消，红心要变回空心
        String ownerAfter = callAuth(get(timelineUrl(familyId, childId)), owner, null);
        assertThat(JsonPath.<Boolean>read(ownerAfter, "$.data[0].likedByMe")).isFalse();
    }

    @Test
    @DisplayName("点赞人身份回落：没设称谓用昵称，昵称也没有显示「家人」")
    void likerLabelFallsBackToNicknameThenFamily() throws Exception {
        String owner = login("mock:openid-card-fallback-owner", "13192000003");
        long familyId = createFamily(owner, "称谓回落的家");
        long childId = addChild(familyId, owner, "团子");

        String parent = login("mock:openid-card-fallback-parent", "13192000004");
        long parentUserId = userIdOf(parent);
        joinAsParent(familyId, parentUserId);
        jdbc.update("UPDATE sys_user SET nickname = '小姨' WHERE id = ?", parentUserId);

        long diaryId = postDiaryId(familyId, owner, childId, "第一次笑出声", null);
        String likeUrl = "/api/families/" + familyId + "/diaries/" + diaryId + "/like";

        // 创建者没设称谓、昵称也是空串 -> 家人
        callAuth(post(likeUrl), owner, null);
        String one = callAuth(get(timelineUrl(familyId, childId)), owner, null);
        assertThat(JsonPath.<String>read(one, "$.data[0].likerLabels")).isEqualTo("家人");
        assertThat(JsonPath.<String>read(one, "$.data[0].myRelation")).isEqualTo("家人");

        // 成员没设称谓但设了昵称 -> 小姨
        callAuth(post(likeUrl), parent, null);
        String two = callAuth(get(timelineUrl(familyId, childId)), parent, null);
        assertThat(JsonPath.<String>read(two, "$.data[0].likerLabels")).isEqualTo("家人、小姨");
        assertThat(JsonPath.<String>read(two, "$.data[0].myRelation")).isEqualTo("小姨");
    }

    @Test
    @DisplayName("时间轴卡片带第二张缩略图：没有图/一张图/两张图的回落与顺序")
    void timelineCardCarriesSecondCover() throws Exception {
        String token = login("mock:openid-card-covers", "13192000005");
        long familyId = createFamily(token, "卡片两图的家");
        long childId = addChild(familyId, token, "小豆");

        // 0 张：两张都为 null，前端整块图片区不渲染
        long none = postDiaryId(familyId, token, childId, "没有图的记录", null);
        // 1 张：只有 coverUrl，secondCoverUrl 为 null（前端单图铺满）
        long first = uploadId(familyId, token, 3, 2);
        long one = postWithImages(familyId, token, childId, "只有一张图", List.of(first));
        // 2 张：两张都有，且顺序 = sort_no 顺序（不是 id 顺序）
        long imgA = uploadId(familyId, token, 3, 2);
        long imgB = uploadId(familyId, token, 4, 3);
        long two = postWithImages(familyId, token, childId, "两张并排", List.of(imgA, imgB));

        String timeline = callAuth(get(timelineUrl(familyId, childId)), token, null);
        assertThat(cardField(timeline, none, "coverUrl")).isNull();
        assertThat(cardField(timeline, none, "secondCoverUrl")).isNull();
        assertThat(cardField(timeline, one, "coverUrl")).isNotNull();
        assertThat(cardField(timeline, one, "secondCoverUrl")).isNull();

        String coverA = jdbc.queryForObject(
                "SELECT COALESCE(thumb_url, preview_url, url) FROM file_asset WHERE id = ?", String.class, imgA);
        String coverB = jdbc.queryForObject(
                "SELECT COALESCE(thumb_url, preview_url, url) FROM file_asset WHERE id = ?", String.class, imgB);
        assertThat(cardField(timeline, two, "coverUrl")).isEqualTo(coverA);
        assertThat(cardField(timeline, two, "secondCoverUrl")).isEqualTo(coverB);
        assertThat(coverA).isNotEqualTo(coverB);
    }

    private static String cardField(String body, long diaryId, String field) {
        List<Object> values = JsonPath.read(body, "$.data[?(@.id == " + diaryId + ")]." + field);
        assertThat(values).as("时间轴里应有 id=%s 的卡片", diaryId).hasSize(1);
        return (String) values.get(0);
    }

    private long postWithImages(long familyId, String token, long childId, String title,
                                List<Long> fileIds) throws Exception {
        String body = "{\"childId\":" + childId + ",\"title\":\"" + title + "\",\"fileIds\":" + fileIds + "}";
        long diaryId = JsonPath.<Number>read(
                callAuth(post("/api/families/" + familyId + "/diaries"), token, body),
                "$.data.diaryId").longValue();
        awaitAuditLandedIfPassMode(diaryId);
        return diaryId;
    }

    private long uploadId(long familyId, String token, int width, int height) throws Exception {
        MockMultipartFile part = new MockMultipartFile("file", "img.png", "image/png", png(width, height));
        String body = mvc.perform(multipart("/api/families/" + familyId + "/files/images")
                        .file(part).header("Authorization", "Bearer " + token))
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
