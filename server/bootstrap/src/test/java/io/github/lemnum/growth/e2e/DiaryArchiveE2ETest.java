package io.github.lemnum.growth.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.jayway.jsonpath.JsonPath;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * 首页归档：日历索引、按月/按日筛选、关键词搜索、历史上的今天。
 *
 * <p>每条用例守一个"写错了也能跑、但用户会当 bug 报"的点：
 * <ol>
 *   <li><b>本地时区</b>：月/日边界按 {@code app.album.tz-offset-minutes} 算，与相册同源；
 *       按 UTC 切会让月初/月末几小时的记录落进相邻的月或日</li>
 *   <li><b>索引条数与可见性同源</b>：作者可见的审核中记录要算进日历条数，家人不算——
 *       否则出现"索引 8 条、点进去 5 条"</li>
 *   <li><b>筛选态下游标不跨界</b>：只看某月时翻页不能滚进上个月</li>
 *   <li><b>搜索转义</b>：关键词里的 {@code % _ \} 是字面量，不是通配符</li>
 *   <li><b>那年今日不含今天</b>：今天的日记在时间轴最上面，不该在"往年今天"再出现一次</li>
 * </ol>
 *
 * <p>手机号独占 {@code 1317000xxx} 段。
 */
class DiaryArchiveE2ETest extends E2eSupport {

    /** 东八区：断言里的"本地时间"都按它换算成 UTC 毫秒。 */
    private static final ZoneOffset CN = ZoneOffset.ofHours(8);

    // ------------------------------------------------------------------ 日历索引与时区

    @Test
    @DisplayName("日历：只出有记录的本地日，条数准确，月份边界按本地时区")
    void calendarListsDaysWithLocalTimezone() throws Exception {
        String token = login("mock:openid-archive-cal", "13170000001");
        long familyId = createFamily(token, "日历索引的家");
        long childId = addChild(familyId, token, "果果");

        // 本地 11-01 00:30 = UTC 10-31 16:30：按 UTC 切会落进 10 月
        postAt(familyId, token, childId, "十一月第一", "正文", cn("2026-11-01T00:30"));
        // 本地 10-31 23:30 = UTC 10-31 15:30：仍然是 10 月最后一天
        postAt(familyId, token, childId, "十月最后", "正文", cn("2026-10-31T23:30"));
        postAt(familyId, token, childId, "十一月第二条", "正文", cn("2026-11-01T12:00"));

        String body = callAuth(get(calendar(familyId, childId)), token, null);
        assertThat(JsonPath.<List<String>>read(body, "$.data[*].date"))
                .containsExactly("2026-11-01", "2026-10-31");
        assertThat(intsOf(body, "$.data[*].count")).containsExactly(2, 1);

        // 索引条数必须等于点进去实际能看到的条数
        assertThat(titlesOf(callAuth(get(timeline(familyId, childId) + "month=2026-11"), token, null),
                "$.data[*].title")).containsExactlyInAnyOrder("十一月第一", "十一月第二条");
        assertThat(titlesOf(callAuth(get(timeline(familyId, childId) + "day=2026-11-01"), token, null),
                "$.data[*].title")).containsExactlyInAnyOrder("十一月第一", "十一月第二条");
        assertThat(titlesOf(callAuth(get(timeline(familyId, childId) + "day=2026-10-31"), token, null),
                "$.data[*].title")).containsExactly("十月最后");
    }

    @Test
    @DisplayName("日历与筛选：作者可见的驳回记录计入条数，家人看不到也不算进索引")
    void calendarCountsMatchTimelineVisibility() throws Exception {
        String authorToken = login("mock:openid-archive-vis-author", "13170000002");
        long familyId = createFamily(authorToken, "可见性一致的家");
        long childId = addChild(familyId, authorToken, "小满");
        String parentToken = login("mock:openid-archive-vis-parent", "13170000003");
        joinAsParent(familyId, userIdOf(parentToken));

        long diaryId = postAt(familyId, authorToken, childId, "待审记录", "正文", cn("2026-11-10T10:00"));
        rejectDiary(diaryId);

        // 作者：日历里有这一天（点进去也看得到）
        String mine = callAuth(get(calendar(familyId, childId)), authorToken, null);
        assertThat(intsOf(mine, "$.data[*].count")).containsExactly(1);
        // 家人：日历里没有这一天——和点进去的结果一致
        String theirs = callAuth(get(calendar(familyId, childId)), parentToken, null);
        assertThat(JsonPath.<List<?>>read(theirs, "$.data")).isEmpty();
        String theirTimeline = callAuth(get(timeline(familyId, childId) + "day=2026-11-10"), parentToken, null);
        assertThat(JsonPath.<List<?>>read(theirTimeline, "$.data")).isEmpty();
    }

    @Test
    @DisplayName("month / day 两端闭死：邻月的 00:01 与 23:59 都不能混进来")
    void monthAndDayFiltersAreExclusiveAtBothEnds() throws Exception {
        String token = login("mock:openid-archive-edge", "13170000004");
        long familyId = createFamily(token, "贴边界的家");
        long childId = addChild(familyId, token, "米粒");

        postAt(familyId, token, childId, "八月末", "正文", cn("2026-08-31T23:59"));
        postAt(familyId, token, childId, "九月一", "正文", cn("2026-09-01T00:01"));
        postAt(familyId, token, childId, "九月末", "正文", cn("2026-09-30T23:59"));
        postAt(familyId, token, childId, "十一", "正文", cn("2026-10-01T00:01"));

        assertThat(titlesOf(callAuth(get(timeline(familyId, childId) + "month=2026-09"), token, null),
                "$.data[*].title")).containsExactly("九月末", "九月一");
        assertThat(titlesOf(callAuth(get(timeline(familyId, childId) + "day=2026-09-01"), token, null),
                "$.data[*].title")).containsExactly("九月一");
        assertThat(titlesOf(callAuth(get(timeline(familyId, childId) + "day=2026-08-31"), token, null),
                "$.data[*].title")).containsExactly("八月末");
    }

    @Test
    @DisplayName("按月筛选下翻页不跨界：本页游标继续拉，不会滚进上个月")
    void monthFilterPaginationStaysInsideTheMonth() throws Exception {
        String token = login("mock:openid-archive-page", "13170000005");
        long familyId = createFamily(token, "按月翻页的家");
        long childId = addChild(familyId, token, "小小");

        postAt(familyId, token, childId, "六月", "正文", cn("2026-06-15T09:00"));
        postAt(familyId, token, childId, "七月一", "正文", cn("2026-07-02T09:00"));
        postAt(familyId, token, childId, "七月二", "正文", cn("2026-07-10T09:00"));
        postAt(familyId, token, childId, "七月三", "正文", cn("2026-07-20T09:00"));

        String page1 = callAuth(get(timeline(familyId, childId) + "month=2026-07&limit=2"), token, null);
        assertThat(titlesOf(page1, "$.data[*].title")).containsExactly("七月三", "七月二");
        long cursorTime = JsonPath.<Number>read(page1, "$.data[1].postTime").longValue();
        long cursorId = JsonPath.<Number>read(page1, "$.data[1].id").longValue();

        String page2 = callAuth(get(timeline(familyId, childId)
                + "month=2026-07&limit=2&cursorTime=" + cursorTime + "&cursorId=" + cursorId), token, null);
        // 只剩 1 条 < limit=2 即到底；六月那条不该出现
        assertThat(titlesOf(page2, "$.data[*].title")).containsExactly("七月一");
    }

    // ------------------------------------------------------------------ 参数校验

    @Test
    @DisplayName("非法 month / day：400/1026；同时传两个：400/1000；陌生人 404/4004")
    void invalidFiltersAreRejected() throws Exception {
        String token = login("mock:openid-archive-bad", "13170000006");
        long familyId = createFamily(token, "筛选写错的家");
        long childId = addChild(familyId, token, "团团");

        for (String badMonth : List.of("2026-13", "2026-1", "2026-00", "202611", "2026-11-01")) {
            String body = callExpect(get(timeline(familyId, childId) + "month=" + badMonth), 400, token, null);
            assertThat(JsonPath.<Integer>read(body, "$.code")).as("month " + badMonth).isEqualTo(1026);
        }
        for (String badDay : List.of("2026-02-31", "2026-9-1", "2026-13-01", "2026-11-01T00:00", "20261101")) {
            String body = callExpect(get(timeline(familyId, childId) + "day=" + badDay), 400, token, null);
            assertThat(JsonPath.<Integer>read(body, "$.code")).as("day " + badDay).isEqualTo(1026);
        }
        String both = callExpect(get(timeline(familyId, childId) + "month=2026-11&day=2026-11-01"), 400, token, null);
        assertThat(JsonPath.<Integer>read(both, "$.code")).isEqualTo(1000);

        String stranger = login("mock:openid-archive-stranger", "13170000007");
        String cal = callExpect(get(calendar(familyId, childId)), 404, stranger, null);
        assertThat(JsonPath.<Integer>read(cal, "$.code")).isEqualTo(4004);
        String search = callExpect(searchGet(familyId, childId).param("q", "测试"), 404, stranger, null);
        assertThat(JsonPath.<Integer>read(search, "$.code")).isEqualTo(4004);
        String onThisDay = callExpect(get(onThisDay(familyId, childId)), 404, stranger, null);
        assertThat(JsonPath.<Integer>read(onThisDay, "$.code")).isEqualTo(4004);
    }

    // ------------------------------------------------------------------ 搜索

    @Test
    @DisplayName("搜索：标题与正文都匹配，空白/超长关键词回 400/1000")
    void searchMatchesTitleAndContent() throws Exception {
        String token = login("mock:openid-archive-search", "13170000008");
        long familyId = createFamily(token, "搜索的家");
        long childId = addChild(familyId, token, "果果");

        postAt(familyId, token, childId, "第一次翻身", "今天自己翻过来了", cn("2026-11-02T09:00"));
        postAt(familyId, token, childId, "逛公园", "看到了长颈鹿", cn("2026-11-03T09:00"));

        assertThat(titlesOf(callAuth(searchGet(familyId, childId).param("q", "翻身"), token, null),
                "$.data[*].title")).containsExactly("第一次翻身");
        assertThat(titlesOf(callAuth(searchGet(familyId, childId).param("q", "长颈鹿"), token, null),
                "$.data[*].title")).containsExactly("逛公园");
        assertThat(titlesOf(callAuth(searchGet(familyId, childId).param("q", "公园"), token, null),
                "$.data[*].title")).containsExactly("逛公园");
        assertThat(JsonPath.<List<?>>read(
                callAuth(searchGet(familyId, childId).param("q", "不存在的词"), token, null),
                "$.data")).isEmpty();

        // 关键词为空/全空白/超长都必须 400：静默忽略空词等于返回全部记录
        for (String badQ : List.of("", "   ", "长".repeat(51))) {
            String body = callExpect(searchGet(familyId, childId).param("q", badQ), 400, token, null);
            assertThat(JsonPath.<Integer>read(body, "$.code")).as("q=[" + badQ + "]").isEqualTo(1000);
        }
        String missing = callExpect(searchGet(familyId, childId), 400, token, null);
        assertThat(JsonPath.<Integer>read(missing, "$.code")).isEqualTo(1000);
    }

    @Test
    @DisplayName("搜索转义通配符：%、_ 按字面量匹配，不是匹配全部")
    void searchEscapesWildcards() throws Exception {
        String token = login("mock:openid-archive-escape", "13170000009");
        long familyId = createFamily(token, "转义的家");
        long childId = addChild(familyId, token, "豆豆");

        postAt(familyId, token, childId, "完成度 100%", "正文", cn("2026-11-04T09:00"));
        postAt(familyId, token, childId, "a_b 测试", "正文", cn("2026-11-05T09:00"));
        postAt(familyId, token, childId, "普通记录", "什么都没有", cn("2026-11-06T09:00"));

        assertThat(titlesOf(callAuth(searchGet(familyId, childId).param("q", "%"), token, null),
                "$.data[*].title")).containsExactly("完成度 100%");
        assertThat(titlesOf(callAuth(searchGet(familyId, childId).param("q", "_"), token, null),
                "$.data[*].title")).containsExactly("a_b 测试");
        assertThat(titlesOf(callAuth(searchGet(familyId, childId).param("q", "100%"), token, null),
                "$.data[*].title")).containsExactly("完成度 100%");
    }

    @Test
    @DisplayName("搜索：可见性与时间轴一致，游标分页不重不漏")
    void searchRespectsVisibilityAndCursor() throws Exception {
        String authorToken = login("mock:openid-archive-search-vis", "13170000010");
        long familyId = createFamily(authorToken, "搜索可见性的家");
        long childId = addChild(familyId, authorToken, "小满");
        String parentToken = login("mock:openid-archive-search-parent", "13170000011");
        joinAsParent(familyId, userIdOf(parentToken));

        long rejected = postAt(familyId, authorToken, childId, "打针 1", "正文", cn("2026-11-07T09:00"));
        postAt(familyId, authorToken, childId, "打针 2", "正文", cn("2026-11-08T09:00"));
        postAt(familyId, authorToken, childId, "打针 3", "正文", cn("2026-11-09T09:00"));
        rejectDiary(rejected);

        // 家人只看到通过的两条；作者三条都能搜到
        assertThat(searchWithCursor(familyId, childId, parentToken, "打针", 10))
                .containsExactly("打针 3", "打针 2");
        assertThat(searchWithCursor(familyId, childId, authorToken, "打针", 10))
                .containsExactly("打针 3", "打针 2", "打针 1");
        // 每页 1 条走三页：不重不漏
        assertThat(searchWithCursor(familyId, childId, authorToken, "打针", 1))
                .containsExactly("打针 3", "打针 2", "打针 1");
    }

    // ------------------------------------------------------------------ 历史上的今天

    @Test
    @DisplayName("那年今日：只出往年同月日，不含今天，不含别的日期，倒序")
    void onThisDayReturnsOnlyPreviousYearsSameDay() throws Exception {
        String token = login("mock:openid-archive-today", "13170000012");
        long familyId = createFamily(token, "那年今日的家");
        long childId = addChild(familyId, token, "果果");

        LocalDate today = LocalDate.now(CN);
        LocalDate sameDay = today.minusYears(1);
        if (sameDay.getMonthValue() != today.getMonthValue() || sameDay.getDayOfMonth() != today.getDayOfMonth()) {
            // 今天是 2 月 29 日时退四年才能拿到同一天
            sameDay = today.minusYears(4);
        }
        postAt(familyId, token, childId, "去年今天上午", "正文",
                LocalDateTime.of(sameDay, LocalTime.of(9, 0)).toInstant(CN).toEpochMilli());
        postAt(familyId, token, childId, "去年今天中午", "正文",
                LocalDateTime.of(sameDay, LocalTime.of(12, 0)).toInstant(CN).toEpochMilli());
        postAt(familyId, token, childId, "去年另一天", "正文",
                LocalDateTime.of(sameDay.minusDays(3), LocalTime.of(9, 0)).toInstant(CN).toEpochMilli());
        // 今天的记录不能混进"那年今日"
        postAt(familyId, token, childId, "今天刚写的", "正文", System.currentTimeMillis() - 1000);

        String body = callAuth(get(onThisDay(familyId, childId)), token, null);
        assertThat(titlesOf(body, "$.data[*].title")).containsExactly("去年今天中午", "去年今天上午");
    }

    @Test
    @DisplayName("那年今日：没有历史记录时返回空数组（不是错误）")
    void onThisDayEmptyWithoutHistory() throws Exception {
        String token = login("mock:openid-archive-today-empty", "13170000013");
        long familyId = createFamily(token, "没有历史的家");
        long childId = addChild(familyId, token, "新生儿");
        postAt(familyId, token, childId, "今天刚写的", "正文", System.currentTimeMillis() - 1000);

        String body = callAuth(get(onThisDay(familyId, childId)), token, null);
        assertThat(JsonPath.<List<?>>read(body, "$.data")).isEmpty();
    }

    // ------------------------------------------------------------------ 历史上的这一天（日记详情入口）

    @Test
    @DisplayName("同月同日：同宝宝、排除锚点自己、不含今天，跨年份同日按时间倒序")
    void sameDayListsOtherSameMonthDayDiariesOfSameChild() throws Exception {
        String token = login("mock:openid-archive-sameday", "13170000014");
        long familyId = createFamily(token, "同月同日的家");
        long childId = addChild(familyId, token, "果果");
        long otherChildId = addChild(familyId, token, "豆豆");

        LocalDate today = LocalDate.now(CN);
        List<LocalDate> pastSameDays = sameDayInPastYears(today, 2);
        LocalDate newerYearSameDay = pastSameDays.get(0);
        LocalDate anchorDay = pastSameDays.get(1);

        long anchorId = postAt(familyId, token, childId, "锚点那条", "正文",
                cn(anchorDay.atTime(10, 0)));
        // 同一年同一天的另一条：是"其他日记"，必须出现
        postAt(familyId, token, childId, "锚点同年的另一条", "正文",
                cn(anchorDay.atTime(20, 0)));
        // 另一年的同月同日：必须出现
        postAt(familyId, token, childId, "更近一年的同日", "正文",
                cn(newerYearSameDay.atTime(9, 0)));
        // 相邻日期：不能混进来
        postAt(familyId, token, childId, "次日", "正文",
                cn(anchorDay.plusDays(1).atTime(9, 0)));
        // 同一个家庭、不同宝宝的同一天：不能混进来
        postAt(familyId, token, otherChildId, "另一个宝宝的同日", "正文",
                cn(anchorDay.atTime(11, 0)));
        // 今天写的两条：锚点是今天时也不能把它们当"历史上的这一天"
        postAt(familyId, token, childId, "今天刚写的 A", "正文", System.currentTimeMillis() - 3000);
        long todayB = postAt(familyId, token, childId, "今天刚写的 B", "正文",
                System.currentTimeMillis() - 1000);

        String body = callAuth(get(sameDay(familyId, childId, anchorId)), token, null);
        assertThat(titlesOf(body, "$.data[*].title"))
                .containsExactly("更近一年的同日", "锚点同年的另一条");

        // 锚定今天写的日记：只列往年的同月同日，今天的另一条不出现、自己也不出现
        String todayBody = callAuth(get(sameDay(familyId, childId, todayB)), token, null);
        assertThat(titlesOf(todayBody, "$.data[*].title"))
                .containsExactly("更近一年的同日", "锚点同年的另一条", "锚点那条");
        assertThat(todayBody).doesNotContain("今天刚写的 A").doesNotContain("今天刚写的 B");
    }

    @Test
    @DisplayName("同月同日：可见性与详情同源；陌生人 404/4004，日记不存在 404/4006")
    void sameDayRespectsVisibilityAndPermissions() throws Exception {
        String authorToken = login("mock:openid-archive-sameday-vis", "13170000015");
        long familyId = createFamily(authorToken, "同日可见性的家");
        long childId = addChild(familyId, authorToken, "小满");
        String parentToken = login("mock:openid-archive-sameday-parent", "13170000016");
        joinAsParent(familyId, userIdOf(parentToken));

        LocalDate pastDay = sameDayInPastYears(LocalDate.now(CN), 1).get(0);
        long anchorId = postAt(familyId, authorToken, childId, "锚点", "正文", cn(pastDay.atTime(9, 0)));
        long rejectedId = postAt(familyId, authorToken, childId, "同日被驳回", "正文",
                cn(pastDay.atTime(15, 0)));
        rejectDiary(rejectedId);

        // 作者看得到自己待审/被驳回的同日记录；家人看不到（与 /on-this-day 同一可见性）
        assertThat(titlesOf(callAuth(get(sameDay(familyId, childId, anchorId)), authorToken, null),
                "$.data[*].title")).containsExactly("同日被驳回");
        assertThat(JsonPath.<List<?>>read(callAuth(get(sameDay(familyId, childId, anchorId)),
                parentToken, null), "$.data")).isEmpty();

        String stranger = login("mock:openid-archive-sameday-stranger", "13170000017");
        String strangerBody = callExpect(get(sameDay(familyId, childId, anchorId)), 404, stranger, null);
        assertThat(JsonPath.<Integer>read(strangerBody, "$.code")).isEqualTo(4004);

        String missing = callExpect(get(sameDay(familyId, childId, 99999999L)), 404, authorToken, null);
        assertThat(JsonPath.<Integer>read(missing, "$.code")).isEqualTo(4006);

        // 锚点日记不属于传入的宝宝：400/1000，别拿别的宝宝的日记当锚点
        long otherChildId = addChild(familyId, authorToken, "另一宝宝");
        String mismatched = callExpect(get(sameDay(familyId, otherChildId, anchorId)), 400,
                authorToken, null);
        assertThat(JsonPath.<Integer>read(mismatched, "$.code")).isEqualTo(1000);
    }

    // ------------------------------------------------------------------ 构造与读取

    /** 时间轴地址，恒以 {@code ?} 结尾，调用方直接拼筛选/游标参数。 */
    private static String timeline(long familyId, long childId) {
        return "/api/families/" + familyId + "/diaries?childId=" + childId + "&";
    }

    private static String calendar(long familyId, long childId) {
        return "/api/families/" + familyId + "/diaries/calendar?childId=" + childId;
    }

    /**
     * 搜索地址。关键词走 {@code .param} 而不是拼在 URL 里：{@code %}、空白、中文拼进 query
     * 会被 MockMvc 再编码一次，测出来的就不是"用户输入的这个词"了。
     */
    private static MockHttpServletRequestBuilder searchGet(long familyId, long childId) {
        return get("/api/families/" + familyId + "/diaries/search").param("childId", String.valueOf(childId));
    }

    private static String onThisDay(long familyId, long childId) {
        return "/api/families/" + familyId + "/diaries/on-this-day?childId=" + childId;
    }

    /** 锚定某条日记的「历史上的这一天」：同一个 /on-this-day 接口加 diaryId 入参。 */
    private static String sameDay(long familyId, long childId, long diaryId) {
        return onThisDay(familyId, childId) + "&diaryId=" + diaryId;
    }

    /**
     * 在 today 之前找 {@code count} 个不同的、月日与 today 相同的年份（最近的在前）。
     * 今天 2 月 29 日时只有闰年能命中，所以最多往后找 12 年。
     */
    private static List<LocalDate> sameDayInPastYears(LocalDate today, int count) {
        List<LocalDate> out = new ArrayList<>();
        for (int yearsAgo = 1; yearsAgo <= 12 && out.size() < count; yearsAgo++) {
            LocalDate day = today.minusYears(yearsAgo);
            if (day.getMonthValue() == today.getMonthValue()
                    && day.getDayOfMonth() == today.getDayOfMonth()) {
                out.add(day);
            }
        }
        assertThat(out).as("找不到足够的往年同月同日").hasSize(count);
        return out;
    }

    private long postAt(long familyId, String token, long childId,
                        String title, String content, long postTime) throws Exception {
        String body = "{\"childId\":" + childId + ",\"title\":\"" + title + "\",\"content\":\"" + content
                + "\",\"postTime\":" + postTime + "}";
        long diaryId = JsonPath.<Number>read(
                callAuth(post("/api/families/" + familyId + "/diaries"), token, body),
                "$.data.diaryId").longValue();
        awaitAuditLandedIfPassMode(diaryId);
        return diaryId;
    }

    /**
     * 把一条已通过的日记改成"机器驳回"。三段一起改：只改 {@code audit_status} 会被
     * 审核回调最后的 {@code refreshAudit} 按分段状态重算回 {@code pass}（竞态，跑快了才不翻车）。
     */
    private void rejectDiary(long diaryId) {
        jdbc.update("UPDATE diary SET audit_status = 'reject', title_audit_status = 'reject', "
                + "text_audit_status = 'reject' WHERE id = ?", diaryId);
    }

    /** 按页拉起搜索，直到返回条数 < limit；返回所有命中的标题（按返回顺序）。 */
    private List<String> searchWithCursor(long familyId, long childId, String token,
                                          String q, int limit) throws Exception {
        List<String> titles = new ArrayList<>();
        Long cursorTime = null;
        Long cursorId = null;
        for (int guard = 0; guard < 20; guard++) {
            MockHttpServletRequestBuilder req = searchGet(familyId, childId)
                    .param("q", q).param("limit", String.valueOf(limit));
            if (cursorTime != null) {
                req = req.param("cursorTime", String.valueOf(cursorTime))
                        .param("cursorId", String.valueOf(cursorId));
            }
            String body = callAuth(req, token, null);
            List<String> page = JsonPath.read(body, "$.data[*].title");
            titles.addAll(page);
            if (page.size() < limit) {
                break;
            }
            cursorTime = JsonPath.<Number>read(body, "$.data[" + (page.size() - 1) + "].postTime").longValue();
            cursorId = JsonPath.<Number>read(body, "$.data[" + (page.size() - 1) + "].id").longValue();
        }
        return titles;
    }

    /** 本地时间串 → UTC 毫秒。 */
    private static long cn(String localDateTime) {
        return LocalDateTime.parse(localDateTime).toInstant(CN).toEpochMilli();
    }

    private static long cn(LocalDateTime localDateTime) {
        return localDateTime.toInstant(CN).toEpochMilli();
    }

    private static List<String> titlesOf(String json, String path) {
        return JsonPath.read(json, path);
    }

    private static List<Integer> intsOf(String json, String path) {
        List<Number> raw = JsonPath.read(json, path);
        return raw.stream().map(Number::intValue).toList();
    }
}
