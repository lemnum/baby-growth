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
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;

/**
 * 相册「历史上的今天」：往年同月日的图片流 + 摘要入口。
 *
 * <p>按"每个决定都有一个必错的实现方式"组织：
 * <ol>
 *   <li><b>不含今天、只出往年同月日</b>：今天的照片在相册最新处，不能再进"往年今天"；
 *       别的日期/别的月日不能混进来</li>
 *   <li><b>可见性与相册逐字一致</b>：审核驳回的图只有作者看得到，摘要张数与图片流同源</li>
 *   <li><b>游标是三元组</b>：同一条日记的多张图、同秒的两条日记翻页不重不漏</li>
 *   <li><b>{@code dayTotal} 在游标过滤之前算</b>：同一天翻页时数字不能掉</li>
 *   <li><b>只出活图</b>：回收站里的日记、已清理的图都不出现，也不计入摘要张数</li>
 *   <li><b>childId 范围</b>：传了只看这个宝宝，不传是全家</li>
 * </ol>
 *
 * <p>手机号独占 {@code 1318000xxx} 段。
 */
class AlbumTodayE2ETest extends E2eSupport {

    /** 东八区：断言里的"本地时间"都按它换算成 UTC 毫秒。 */
    private static final ZoneOffset CN = ZoneOffset.ofHours(8);

    // ------------------------------------------------------------------ 摘要与图片流

    @Test
    @DisplayName("往年同月日：跨年、倒序、不含今天与别的日期，摘要张数/封面与图片流一致")
    void summaryAndStreamCoverPastSameDayOnly() throws Exception {
        String token = login("mock:openid-albumtoday-main", "13180000001");
        long familyId = createFamily(token, "相册那年今日的家");
        long childId = addChild(familyId, token, "果果");

        LocalDate today = LocalDate.now(CN);
        LocalDate lastYear = sameDayYearsAgo(today, 1);
        LocalDate twoYearsAgo = sameDayYearsAgo(today, 2);

        long last1 = uploadId(familyId, token, 3, 2);
        long last2 = uploadId(familyId, token, 3, 2);
        long noon = uploadId(familyId, token, 3, 2);
        long older = uploadId(familyId, token, 3, 2);
        long otherDay = uploadId(familyId, token, 3, 2);

        postWithImages(familyId, token, childId, "去年上午",
                List.of(last1, last2), at(lastYear, 9, 0));
        postWithImages(familyId, token, childId, "去年中午", List.of(noon), at(lastYear, 12, 0));
        postWithImages(familyId, token, childId, "前年同月日", List.of(older),
                at(twoYearsAgo, 10, 0));
        postWithImages(familyId, token, childId, "别的日期", List.of(otherDay),
                at(lastYear.minusDays(3), 9, 0));

        // 今天的照片必须被排除（post_time < 本地今天 00:00）
        long now = System.currentTimeMillis();
        LocalDate nowLocal = LocalDateTime.ofInstant(Instant.ofEpochMilli(now - 1000), CN).toLocalDate();
        Long todayFile = null;
        if (nowLocal.equals(today)) {
            todayFile = uploadId(familyId, token, 3, 2);
            postWithImages(familyId, token, childId, "今天刚发的", List.of(todayFile), now - 1000);
        }

        String summary = callAuth(get(todaySummary(familyId, childId)), token, null);
        assertThat(JsonPath.<Number>read(summary, "$.data.count").intValue()).isEqualTo(4);
        List<String> covers = JsonPath.read(summary, "$.data.coverUrls");
        assertThat(covers).hasSize(3);

        String body = callAuth(get(todayStream(familyId, childId)), token, null);
        List<Long> fileIds = longsOf(body, "$.data.images[*].fileId");
        assertThat(fileIds).containsExactly(noon, last1, last2, older);
        if (todayFile != null) {
            assertThat(fileIds).doesNotContain(todayFile);
        }
        assertThat(JsonPath.<List<String>>read(body, "$.data.images[*].day"))
                .containsExactly(lastYear.toString(), lastYear.toString(),
                        lastYear.toString(), twoYearsAgo.toString());
        // 同一天 3 张、前年 1 张：dayTotal 是该日总张数，不是"这一页的条数"
        assertThat(intsOf(body, "$.data.images[*].dayTotal")).containsExactly(3, 3, 3, 1);
        assertThat(JsonPath.<Boolean>read(body, "$.data.hasMore")).isFalse();
        assertThat(JsonPath.<Object>read(body, "$.data.nextCursor")).isNull();

        // 封面就是时间倒序的前 3 张（与图片流同一个 url 口径）
        assertThat(covers).containsExactly(
                JsonPath.<String>read(body, "$.data.images[0].thumbUrl"),
                JsonPath.<String>read(body, "$.data.images[1].thumbUrl"),
                JsonPath.<String>read(body, "$.data.images[2].thumbUrl"));
    }

    @Test
    @DisplayName("可见性：审核驳回的图只有作者看得到，家人摘要与图片流都不包含")
    void rejectedImagesAreAuthorOnly() throws Exception {
        String authorToken = login("mock:openid-albumtoday-author", "13180000002");
        long familyId = createFamily(authorToken, "相册驳回的家");
        long childId = addChild(familyId, authorToken, "小满");
        String parentToken = login("mock:openid-albumtoday-parent", "13180000003");
        joinAsParent(familyId, userIdOf(parentToken));

        LocalDate lastYear = sameDayYearsAgo(LocalDate.now(CN), 1);
        long diaryId = postWithImages(familyId, authorToken, childId, "待审的照片",
                List.of(uploadId(familyId, authorToken, 3, 2)), at(lastYear, 10, 0));
        rejectDiary(diaryId);

        String mineSummary = callAuth(get(todaySummary(familyId, childId)), authorToken, null);
        assertThat(JsonPath.<Number>read(mineSummary, "$.data.count").intValue()).isEqualTo(1);
        String mine = callAuth(get(todayStream(familyId, childId)), authorToken, null);
        assertThat(longsOf(mine, "$.data.images[*].fileId")).hasSize(1);
        assertThat(intsOf(mine, "$.data.images[*].dayTotal")).containsExactly(1);

        String theirsSummary = callAuth(get(todaySummary(familyId, childId)), parentToken, null);
        assertThat(JsonPath.<Number>read(theirsSummary, "$.data.count").intValue()).isZero();
        assertThat(JsonPath.<List<?>>read(theirsSummary, "$.data.coverUrls")).isEmpty();
        String theirs = callAuth(get(todayStream(familyId, childId)), parentToken, null);
        assertThat(JsonPath.<List<?>>read(theirs, "$.data.images")).isEmpty();
    }

    // ------------------------------------------------------------------ 分页

    @Test
    @DisplayName("游标：同一条日记多图 + 同秒两条日记翻页不重不漏，dayTotal 稳定")
    void cursorWalksAllImagesWithoutDuplicates() throws Exception {
        String token = login("mock:openid-albumtoday-cursor", "13180000004");
        long familyId = createFamily(token, "相册翻页的家");
        long childId = addChild(familyId, token, "小小");
        LocalDate lastYear = sameDayYearsAgo(LocalDate.now(CN), 1);
        long sameTime = at(lastYear, 9, 0);

        List<Long> xFiles = List.of(
                uploadId(familyId, token, 3, 2), uploadId(familyId, token, 3, 2),
                uploadId(familyId, token, 3, 2), uploadId(familyId, token, 3, 2));
        List<Long> yFiles = List.of(
                uploadId(familyId, token, 3, 2), uploadId(familyId, token, 3, 2),
                uploadId(familyId, token, 3, 2));
        // 同一秒的两次发布：后发的那条 diary_id 更大，排在前面；游标必须带 sortNo 才能走完前一条的 4 张
        postWithImages(familyId, token, childId, "先发", xFiles, sameTime);
        postWithImages(familyId, token, childId, "后发", yFiles, sameTime);

        List<Long> expected = new ArrayList<>();
        expected.addAll(yFiles);
        expected.addAll(xFiles);

        List<Long> seen = new ArrayList<>();
        String cursorQuery = "";
        int pages = 0;
        while (true) {
            String body = callAuth(get(todayStream(familyId, childId) + "limit=2" + cursorQuery),
                    token, null);
            List<Long> pageFiles = longsOf(body, "$.data.images[*].fileId");
            seen.addAll(pageFiles);
            // 同一天内翻页，dayTotal 必须恒为 7 —— 窗口函数算在游标过滤之前才有这个性质
            assertThat(intsOf(body, "$.data.images[*].dayTotal")).allMatch(total -> total == 7);
            pages++;
            if (!JsonPath.<Boolean>read(body, "$.data.hasMore")) {
                break;
            }
            cursorQuery = "&cursorTime=" + JsonPath.<Number>read(body, "$.data.nextCursor.time").longValue()
                    + "&cursorDiaryId=" + JsonPath.<Number>read(body, "$.data.nextCursor.diaryId").longValue()
                    + "&cursorSortNo=" + JsonPath.<Number>read(body, "$.data.nextCursor.sortNo").intValue();
        }

        // 7 张、每页 2 张 → 2 + 2 + 2 + 1，共 4 页
        assertThat(pages).isEqualTo(4);
        assertThat(seen).containsExactlyElementsOf(expected);
        assertThat(seen).doesNotHaveDuplicates();

        String summary = callAuth(get(todaySummary(familyId, childId)), token, null);
        assertThat(JsonPath.<Number>read(summary, "$.data.count").intValue()).isEqualTo(7);
        assertThat(JsonPath.<List<?>>read(summary, "$.data.coverUrls")).hasSize(3);
    }

    // ------------------------------------------------------------------ 范围与过滤

    @Test
    @DisplayName("childId：传了只出这个宝宝，不传是全家，dayTotal 跟着范围变")
    void childFilterSeparatesBabies() throws Exception {
        String token = login("mock:openid-albumtoday-child", "13180000005");
        long familyId = createFamily(token, "相册两个宝宝的家");
        long elder = addChild(familyId, token, "大宝");
        long younger = addChild(familyId, token, "二宝");
        LocalDate lastYear = sameDayYearsAgo(LocalDate.now(CN), 1);
        long at = at(lastYear, 8, 0);

        long elder1 = uploadId(familyId, token, 3, 2);
        long elder2 = uploadId(familyId, token, 3, 2);
        long younger1 = uploadId(familyId, token, 3, 2);
        postWithImages(familyId, token, elder, "大宝的", List.of(elder1, elder2), at);
        postWithImages(familyId, token, younger, "二宝的", List.of(younger1), at);

        String elderSummary = callAuth(get(todaySummary(familyId, elder)), token, null);
        assertThat(JsonPath.<Number>read(elderSummary, "$.data.count").intValue()).isEqualTo(2);
        String elderBody = callAuth(get(todayStream(familyId, elder)), token, null);
        assertThat(longsOf(elderBody, "$.data.images[*].fileId")).containsExactlyInAnyOrder(elder1, elder2);
        assertThat(intsOf(elderBody, "$.data.images[*].dayTotal")).containsOnly(2);
        assertThat(JsonPath.<List<String>>read(elderBody, "$.data.images[*].day"))
                .containsOnly(lastYear.toString());

        String familySummary = callAuth(get(todaySummary(familyId, null)), token, null);
        assertThat(JsonPath.<Number>read(familySummary, "$.data.count").intValue()).isEqualTo(3);
        String familyBody = callAuth(get(todayStream(familyId, null)), token, null);
        assertThat(longsOf(familyBody, "$.data.images[*].fileId"))
                .containsExactlyInAnyOrder(elder1, elder2, younger1);
        assertThat(intsOf(familyBody, "$.data.images[*].dayTotal")).containsOnly(3);
    }

    @Test
    @DisplayName("回收站与已清理：摘要张数和图片流都不包含，空结果返回 0 / 空数组")
    void deletedAndPurgedImagesAreExcluded() throws Exception {
        String token = login("mock:openid-albumtoday-alive", "13180000006");
        long familyId = createFamily(token, "相册活图的家");
        long childId = addChild(familyId, token, "豆豆");
        LocalDate lastYear = sameDayYearsAgo(LocalDate.now(CN), 1);

        long good = uploadId(familyId, token, 3, 2);
        long inTrash = uploadId(familyId, token, 3, 2);
        long purged = uploadId(familyId, token, 3, 2);
        postWithImages(familyId, token, childId, "留着的", List.of(good), at(lastYear, 9, 0));
        long trashDiary = postWithImages(familyId, token, childId, "要删的",
                List.of(inTrash), at(lastYear, 10, 0));
        postWithImages(familyId, token, childId, "会被清理的", List.of(purged), at(lastYear, 11, 0));

        callAuth(delete("/api/families/" + familyId + "/diaries/" + trashDiary), token, null);
        jdbc.update("UPDATE file_asset SET status = 'purged' WHERE id = ?", purged);

        String summary = callAuth(get(todaySummary(familyId, childId)), token, null);
        assertThat(JsonPath.<Number>read(summary, "$.data.count").intValue()).isEqualTo(1);
        assertThat(JsonPath.<List<?>>read(summary, "$.data.coverUrls")).hasSize(1);

        String body = callAuth(get(todayStream(familyId, childId)), token, null);
        assertThat(longsOf(body, "$.data.images[*].fileId")).containsExactly(good);
        assertThat(intsOf(body, "$.data.images[*].dayTotal")).containsExactly(1);

        // 没有任何往年同月日记录：空摘要 + 空图片流，不是错误
        String other = login("mock:openid-albumtoday-empty", "13180000007");
        long emptyFamily = createFamily(other, "相册空历史的家");
        long emptyChild = addChild(emptyFamily, other, "新生儿");
        String emptySummary = callAuth(get(todaySummary(emptyFamily, emptyChild)), other, null);
        assertThat(JsonPath.<Number>read(emptySummary, "$.data.count").intValue()).isZero();
        assertThat(JsonPath.<List<?>>read(emptySummary, "$.data.coverUrls")).isEmpty();
        String emptyBody = callAuth(get(todayStream(emptyFamily, emptyChild)), other, null);
        assertThat(JsonPath.<List<?>>read(emptyBody, "$.data.images")).isEmpty();
        assertThat(JsonPath.<Boolean>read(emptyBody, "$.data.hasMore")).isFalse();
        assertThat(JsonPath.<Object>read(emptyBody, "$.data.nextCursor")).isNull();
    }

    @Test
    @DisplayName("陌生人：摘要与图片流都是 404/4004，不泄露有没有照片")
    void strangerGetsNotFound() throws Exception {
        String ownerToken = login("mock:openid-albumtoday-own", "13180000008");
        long familyId = createFamily(ownerToken, "相册别人的家");
        long childId = addChild(familyId, ownerToken, "别人家的娃");
        LocalDate lastYear = sameDayYearsAgo(LocalDate.now(CN), 1);
        postWithImages(familyId, ownerToken, childId, "往年今天",
                List.of(uploadId(familyId, ownerToken, 3, 2)), at(lastYear, 9, 0));

        String stranger = login("mock:openid-albumtoday-stranger", "13180000009");
        String summary = callExpect(get(todaySummary(familyId, childId)), 404, stranger, null);
        assertThat(JsonPath.<Integer>read(summary, "$.code")).isEqualTo(4004);
        String stream = callExpect(get(todayStream(familyId, childId)), 404, stranger, null);
        assertThat(JsonPath.<Integer>read(stream, "$.code")).isEqualTo(4004);
    }

    // ------------------------------------------------------------------ 构造

    private static String todaySummary(long familyId, Long childId) {
        return "/api/families/" + familyId + "/diaries/album/on-this-day/summary"
                + (childId == null ? "" : "?childId=" + childId);
    }

    /** 恒以 {@code ?} 结尾：调用方直接拼 {@code limit=} / 游标参数。 */
    private static String todayStream(long familyId, Long childId) {
        return "/api/families/" + familyId + "/diaries/album/on-this-day?"
                + (childId == null ? "" : "childId=" + childId + "&");
    }

    private static LocalDate sameDayYearsAgo(LocalDate today, int years) {
        LocalDate date = today.minusYears(years);
        // 2 月 29 日只在闰年存在：退到最近一个同月同日的闰年，不退成 2 月 28 日
        while (date.getMonthValue() != today.getMonthValue() || date.getDayOfMonth() != today.getDayOfMonth()) {
            date = date.minusYears(1);
        }
        return date;
    }

    private static long at(LocalDate date, int hour, int minute) {
        return LocalDateTime.of(date, LocalTime.of(hour, minute)).toInstant(CN).toEpochMilli();
    }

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
        awaitAuditLandedIfPassMode(diaryId);
        return diaryId;
    }

    /** 三段一起改成驳回：只改 audit_status 会被异步审核末尾的 refreshAudit 按分段重算回 pass。 */
    private void rejectDiary(long diaryId) {
        jdbc.update("UPDATE diary SET audit_status = 'reject', title_audit_status = 'reject', "
                + "text_audit_status = 'reject' WHERE id = ?", diaryId);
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
