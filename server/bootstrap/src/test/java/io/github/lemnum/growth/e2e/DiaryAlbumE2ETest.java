package io.github.lemnum.growth.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;

/**
 * 相册：按月分组的图片宫格（03 §8 那条 P0）。
 *
 * <p>按"每个决定都有一个必错的实现方式"来组织：
 * <ol>
 *   <li><b>时区</b>：{@code post_time} 是 UTC 毫秒，直接按 UTC 分月会让"11 月 1 日 00:30 发的图"
 *       落进 10 月。这条只在月末月初几小时里错，肉眼测不出来，只能靠用例守住</li>
 *   <li><b>可见性</b>：与时间轴逐字一致。少写一条不报错，只是审核驳回的图会出现在全家相册里</li>
 *   <li><b>游标是三元组</b>：同一条日记的 9 张图 {@code (postTime, diaryId)} 完全相同，
 *       只用两元组翻页会整段跳过</li>
 *   <li><b>{@code monthTotal} 在游标过滤之前算</b>：算在之后，同一个月的数字会"越翻越多"</li>
 *   <li><b>只出活着的图</b>：日记进了回收站、图被 purge 了，都不该出现在宫格里</li>
 * </ol>
 *
 * <p>手机号独占 {@code 13620000xxx} 段。
 */
class DiaryAlbumE2ETest extends E2eSupport {

    /** 东八区：断言里的"本地时间"都按它换算成 UTC 毫秒。 */
    private static final ZoneOffset CN = ZoneOffset.ofHours(8);

    // ------------------------------------------------------------------ 分月与时区

    @Test
    @DisplayName("按月分组：倒序、每月张数准确、跨月边界按本地时区算")
    void groupsByLocalMonth() throws Exception {
        String token = login("mock:openid-album-month", "13620000001");
        long familyId = createFamily(token, "相册分月的家");
        long childId = addChild(familyId, token, "果果");

        // 本地 11-01 00:30 = UTC 10-31 16:30。按 UTC 分月会落进 10 月，按本地月才是 11 月
        postWithImages(familyId, token, childId, "十一月第一张",
                List.of(uploadId(familyId, token, 3, 2), uploadId(familyId, token, 3, 2)),
                cn("2026-11-01T00:30"));
        postWithImages(familyId, token, childId, "十月那张",
                List.of(uploadId(familyId, token, 4, 3)),
                cn("2026-10-15T12:00"));
        // 本地 09-30 23:30 = UTC 09-30 15:30，仍然是 9 月；取 23:30 是为了贴住月末
        postWithImages(familyId, token, childId, "九月最后一张",
                List.of(uploadId(familyId, token, 5, 4), uploadId(familyId, token, 5, 4),
                        uploadId(familyId, token, 5, 4)),
                cn("2026-09-30T23:30"));

        String body = callAuth(get(albumMonths(familyId, childId)), token, null);
        assertThat(JsonPath.<List<String>>read(body, "$.data[*].month"))
                .containsExactly("2026-11", "2026-10", "2026-09");
        assertThat(intsOf(body, "$.data[*].imageCount")).containsExactly(2, 1, 3);

        // 封面是该月最新一条日记的第 0 张图
        String images = callAuth(get(album(familyId, childId) + "month=2026-11"), token, null);
        assertThat(JsonPath.<String>read(body, "$.data[0].coverUrl"))
                .isEqualTo(JsonPath.<String>read(images, "$.data.images[0].url"));
        assertThat(JsonPath.<Number>read(body, "$.data[0].coverWidth").intValue()).isEqualTo(3);
        assertThat(JsonPath.<Number>read(body, "$.data[0].coverHeight").intValue()).isEqualTo(2);
    }

    @Test
    @DisplayName("month 参数两端都闭死：08-31 23:59 那条不能漏进 09 月，10 月也不能被带进来")
    void monthFilterIsExclusiveOnBothEnds() throws Exception {
        String token = login("mock:openid-album-edge", "13620000002");
        long familyId = createFamily(token, "贴边界的家");
        long childId = addChild(familyId, token, "米粒");

        long aug = uploadId(familyId, token, 2, 2);
        long sep = uploadId(familyId, token, 2, 2);
        long oct = uploadId(familyId, token, 2, 2);
        postWithImages(familyId, token, childId, "八月月末", List.of(aug), cn("2026-08-31T23:59"));
        postWithImages(familyId, token, childId, "九月月初", List.of(sep), cn("2026-09-01T00:01"));
        postWithImages(familyId, token, childId, "十月月初", List.of(oct), cn("2026-10-01T00:01"));

        String body = callAuth(get(album(familyId, childId) + "month=2026-09"), token, null);
        assertThat(longsOf(body, "$.data.images[*].fileId")).containsExactly(sep);
        // monthTotal 是"该月总数"，不是"这一页的条数"
        assertThat(JsonPath.<Number>read(body, "$.data.images[0].monthTotal").intValue()).isEqualTo(1);
        assertThat(JsonPath.<Boolean>read(body, "$.data.hasMore")).isFalse();
    }

    // ------------------------------------------------------------------ 可见性

    @Test
    @DisplayName("审核驳回的图：作者自己看得到，家人看不到")
    void rejectedDiaryImagesAreAuthorOnly() throws Exception {
        String authorToken = login("mock:openid-album-author", "13620000011");
        long familyId = createFamily(authorToken, "驳回相册的家");
        long childId = addChild(familyId, authorToken, "小满");
        String parentToken = login("mock:openid-album-parent", "13620000012");
        joinAsParent(familyId, userIdOf(parentToken));

        long diaryId = postWithImages(familyId, authorToken, childId, "待审的",
                List.of(uploadId(familyId, authorToken, 3, 3)), cn("2026-11-10T10:00"));
        jdbc.update("UPDATE diary SET audit_status = 'reject' WHERE id = ?", diaryId);

        // 作者：自己发的驳回内容自己能看到（否则改不了）
        String mine = callAuth(get(album(familyId, childId)), authorToken, null);
        assertThat(longsOf(mine, "$.data.images[*].fileId")).hasSize(1);

        // 家人：一条都不该有。少写可见性条件时这一条会失败，而手工点页面几乎发现不了
        String theirs = callAuth(get(album(familyId, childId)), parentToken, null);
        assertThat(JsonPath.<List<?>>read(theirs, "$.data.images")).isEmpty();
        String theirMonths = callAuth(get(albumMonths(familyId, childId)), parentToken, null);
        assertThat(JsonPath.<List<?>>read(theirMonths, "$.data")).isEmpty();
    }

    @Test
    @DisplayName("日记进了回收站：图从相册消失，恢复后原样回来")
    void deletedDiaryImagesLeaveTheAlbum() throws Exception {
        String token = login("mock:openid-album-deleted", "13620000013");
        long familyId = createFamily(token, "回收站相册的家");
        long childId = addChild(familyId, token, "豆豆");
        long fileId = uploadId(familyId, token, 3, 2);
        long diaryId = postWithImages(familyId, token, childId, "会被删的",
                List.of(fileId), cn("2026-11-12T09:00"));

        assertThat(longsOf(callAuth(get(album(familyId, childId)), token, null),
                "$.data.images[*].fileId")).containsExactly(fileId);

        callAuth(delete("/api/families/" + familyId + "/diaries/" + diaryId), token, null);
        assertThat(JsonPath.<List<?>>read(callAuth(get(album(familyId, childId)), token, null),
                "$.data.images")).isEmpty();
        assertThat(JsonPath.<List<?>>read(callAuth(get(albumMonths(familyId, childId)), token, null),
                "$.data")).isEmpty();

        callAuth(post("/api/families/" + familyId + "/diaries/" + diaryId + "/restore"), token, null);
        assertThat(longsOf(callAuth(get(album(familyId, childId)), token, null),
                "$.data.images[*].fileId")).containsExactly(fileId);
    }

    @Test
    @DisplayName("图已经被物理清理（purged）：不留一个 404 的空格子")
    void purgedImagesAreSkipped() throws Exception {
        String token = login("mock:openid-album-purged", "13620000014");
        long familyId = createFamily(token, "清理过的家");
        long childId = addChild(familyId, token, "团团");

        long alive = uploadId(familyId, token, 3, 2);
        long dead = uploadId(familyId, token, 3, 2);
        postWithImages(familyId, token, childId, "两张图", List.of(alive, dead), cn("2026-11-13T09:00"));
        jdbc.update("UPDATE file_asset SET status = 'purged' WHERE id = ?", dead);

        String body = callAuth(get(album(familyId, childId)), token, null);
        assertThat(longsOf(body, "$.data.images[*].fileId")).containsExactly(alive);
        // 张数也要跟着少：不然标题写"2 张"、宫格里只有 1 张
        String months = callAuth(get(albumMonths(familyId, childId)), token, null);
        assertThat(JsonPath.<Number>read(months, "$.data[0].imageCount").intValue()).isEqualTo(1);
    }

    // ------------------------------------------------------------------ 分页

    @Test
    @DisplayName("游标：同一条日记的 9 张图翻页不重不漏，monthTotal 不随页数变")
    void cursorWalksEveryImageOfOneDiary() throws Exception {
        String token = login("mock:openid-album-cursor", "13620000015");
        long familyId = createFamily(token, "多图翻页的家");
        long childId = addChild(familyId, token, "小小");

        List<Long> files = new ArrayList<>();
        for (int i = 0; i < 9; i++) {
            files.add(uploadId(familyId, token, 4, 3));
        }
        postWithImages(familyId, token, childId, "九宫格", files, cn("2026-11-14T09:00"));

        // 每页 4 张：9 张要走三页（4 + 4 + 1）
        List<Long> seen = new ArrayList<>();
        String cursorQuery = "";
        int pages = 0;
        while (true) {
            String body = callAuth(get(album(familyId, childId) + "limit=4" + cursorQuery), token, null);
            seen.addAll(longsOf(body, "$.data.images[*].fileId"));
            // 同一月内翻页，monthTotal 必须恒为 9 —— 窗口函数算在游标过滤之前才有这个性质
            assertThat(intsOf(body, "$.data.images[*].monthTotal")).allMatch(total -> total == 9);
            pages++;
            if (!JsonPath.<Boolean>read(body, "$.data.hasMore")) {
                break;
            }
            cursorQuery = "&cursorTime=" + JsonPath.<Number>read(body, "$.data.nextCursor.time").longValue()
                    + "&cursorDiaryId=" + JsonPath.<Number>read(body, "$.data.nextCursor.diaryId").longValue()
                    + "&cursorSortNo=" + JsonPath.<Number>read(body, "$.data.nextCursor.sortNo").intValue();
        }

        assertThat(pages).isEqualTo(3);
        assertThat(seen).containsExactlyElementsOf(files);
        assertThat(seen).doesNotHaveDuplicates();
    }

    @Test
    @DisplayName("游标：同秒发布的两条日记都不会被跳过（补录场景）")
    void cursorCrossesDiariesWithSamePostTime() throws Exception {
        String token = login("mock:openid-album-samesec", "13620000016");
        long familyId = createFamily(token, "同秒补录的家");
        long childId = addChild(familyId, token, "双双");

        long at = cn("2026-11-15T09:00");
        long first = uploadId(familyId, token, 3, 2);
        long second = uploadId(familyId, token, 3, 2);
        long third = uploadId(familyId, token, 3, 2);
        // 同一秒的两次补录：游标若只比 post_time，第二条会被整条跳过
        postWithImages(familyId, token, childId, "第一条", List.of(first, second), at);
        postWithImages(familyId, token, childId, "第二条", List.of(third), at);

        List<Long> seen = new ArrayList<>();
        String cursorQuery = "";
        while (true) {
            String body = callAuth(get(album(familyId, childId) + "limit=2" + cursorQuery), token, null);
            seen.addAll(longsOf(body, "$.data.images[*].fileId"));
            if (!JsonPath.<Boolean>read(body, "$.data.hasMore")) {
                break;
            }
            cursorQuery = "&cursorTime=" + JsonPath.<Number>read(body, "$.data.nextCursor.time").longValue()
                    + "&cursorDiaryId=" + JsonPath.<Number>read(body, "$.data.nextCursor.diaryId").longValue()
                    + "&cursorSortNo=" + JsonPath.<Number>read(body, "$.data.nextCursor.sortNo").intValue();
        }
        assertThat(seen).containsExactlyInAnyOrder(first, second, third);
    }

    // ------------------------------------------------------------------ 范围与鉴权

    @Test
    @DisplayName("childId：只出这个宝宝的图，不传就是全家")
    void childFilterSeparatesBabies() throws Exception {
        String token = login("mock:openid-album-child", "13620000017");
        long familyId = createFamily(token, "两个宝宝的家");
        long elder = addChild(familyId, token, "大宝");
        long younger = addChild(familyId, token, "二宝");

        long elderFile = uploadId(familyId, token, 3, 2);
        long youngerFile = uploadId(familyId, token, 3, 2);
        postWithImages(familyId, token, elder, "大宝的", List.of(elderFile), cn("2026-11-16T09:00"));
        postWithImages(familyId, token, younger, "二宝的", List.of(youngerFile), cn("2026-11-16T10:00"));

        assertThat(longsOf(callAuth(get(album(familyId, elder)), token, null),
                "$.data.images[*].fileId")).containsExactly(elderFile);
        assertThat(longsOf(callAuth(get(album(familyId, null)), token, null),
                "$.data.images[*].fileId")).containsExactlyInAnyOrder(elderFile, youngerFile);
    }

    @Test
    @DisplayName("不是家庭成员：404/4004，且别人的 childId 也不能借道来查")
    void strangerGetsNotFound() throws Exception {
        String ownerToken = login("mock:openid-album-own", "13620000018");
        long familyId = createFamily(ownerToken, "别人的家");
        long childId = addChild(familyId, ownerToken, "别人家的娃");
        postWithImages(familyId, ownerToken, childId, "别人家的图",
                List.of(uploadId(familyId, ownerToken, 3, 2)), cn("2026-11-17T09:00"));

        String stranger = login("mock:openid-album-stranger", "13620000019");
        String body = callExpect(get(album(familyId, childId)), 404, stranger, null);
        assertThat(JsonPath.<Integer>read(body, "$.code")).isEqualTo(4004);
        String months = callExpect(get(albumMonths(familyId, childId)), 404, stranger, null);
        assertThat(JsonPath.<Integer>read(months, "$.code")).isEqualTo(4004);
    }

    @Test
    @DisplayName("month 格式不对：400/1026，不静默返回全家所有图")
    void invalidMonthIsRejected() throws Exception {
        String token = login("mock:openid-album-badmonth", "13620000020");
        long familyId = createFamily(token, "月份写错的家");
        long childId = addChild(familyId, token, "果果");

        for (String bad : List.of("2026-13", "2026-1", "2026-00", "202611", "2026-11-01")) {
            String body = callExpect(get(album(familyId, childId) + "month=" + bad), 400, token, null);
            assertThat(JsonPath.<Integer>read(body, "$.code"))
                    .as("月份 " + bad).isEqualTo(1026);
        }
    }

    // ------------------------------------------------------------------ 构造

    /** 相册地址，<b>恒以 {@code ?} 结尾</b>：调用方直接拼 {@code month=} / {@code limit=}，不用判有没有问号。 */
    private static String album(long familyId, Long childId) {
        return "/api/families/" + familyId + "/diaries/album?"
                + (childId == null ? "" : "childId=" + childId + "&");
    }

    private static String albumMonths(long familyId, Long childId) {
        return "/api/families/" + familyId + "/diaries/album/months"
                + (childId == null ? "" : "?childId=" + childId);
    }

    /** 本地时间串 → UTC 毫秒。测试里所有"几月几号"都是东八区的本地时间。 */
    private static long cn(String localDateTime) {
        return LocalDateTime.parse(localDateTime).toInstant(CN).toEpochMilli();
    }

    /** JSON 里的数字解出来可能是 Integer，直接和 long 比永远不等，统一转一次。 */
    private static List<Long> longsOf(String json, String path) {
        List<Number> raw = JsonPath.read(json, path);
        return raw.stream().map(Number::longValue).toList();
    }

    private static List<Integer> intsOf(String json, String path) {
        List<Number> raw = JsonPath.read(json, path);
        return raw.stream().map(Number::intValue).toList();
    }

    private long postWithImages(long familyId, String token, long childId, String title,
                                List<Long> fileIds, long postTime) throws Exception {
        String body = "{\"childId\":" + childId + ",\"title\":\"" + title + "\""
                + ",\"postTime\":" + postTime + ",\"fileIds\":" + fileIds + "}";
        long diaryId = JsonPath.<Number>read(
                callAuth(post("/api/families/" + familyId + "/diaries"), token, body),
                "$.data.diaryId").longValue();
        // 相册按日记的 audit_status 过滤，异步审核没落地时相册里看不到——这不是要测的东西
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
