package io.github.lemnum.growth.application.diary;

import io.github.lemnum.growth.application.family.FamilyService;
import io.github.lemnum.growth.application.model.Views.AlbumImage;
import io.github.lemnum.growth.application.model.Views.AlbumMonth;
import io.github.lemnum.growth.application.model.Views.AlbumTodayImage;
import io.github.lemnum.growth.application.model.Views.AlbumTodaySummary;
import io.github.lemnum.growth.application.port.AlbumStore;
import io.github.lemnum.growth.common.business.diary.DiaryPeriods;
import java.time.Clock;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * 相册用例：按月分组的图片宫格。
 *
 * <p>只有两条读路径，但每条都有一处"看着能跑、实际会错"的地方：
 * <ol>
 *   <li><b>时区</b>：{@code post_time} 是 UTC 毫秒，"11 月"是本地月。分月用的偏移与算分页
 *       边界的偏移必须是同一个值，否则月末月初几小时内的图会掉出列表——只在跨月那几小时复现。</li>
 *   <li><b>可见性</b>：与时间轴逐字相同（{@code pass} 或作者本人）。少写这一条不会报错，
 *       只会让审核驳回的图出现在全家人的相册里，而这正是审核要挡的东西。</li>
 * </ol>
 *
 * <p>不校验"这个家庭有没有图"再返回：空相册是正常状态（新家庭、纯文字家庭），
 * 前端要画空态而不是错误态。
 */
@Service
public class DiaryAlbumService {

    /** 最多回溯 120 个月（10 年）。再老的月份靠"按年月跳转"去拿，不在首屏一次拉完。 */
    private static final int MAX_MONTHS = 120;
    private static final int DEFAULT_MONTHS = 120;

    /** 相册是宫格，一屏能看十几张，一页给 60 张够两屏滚动；硬上限 200 防 pageSize=999999。 */
    private static final int DEFAULT_PAGE_SIZE = 60;
    private static final int MAX_PAGE_SIZE = 200;

    /** 「历史上的今天」入口横幅最多带 3 张缩略图，再多横幅一行放不下。 */
    private static final int TODAY_SUMMARY_COVERS = 3;

    /** 月份/日期的格式校验与本地时区换算统一在 {@link DiaryPeriods}，这里只持有偏移值。 */
    private final AlbumStore album;
    private final FamilyService familyService;
    private final Clock clock;
    private final int tzOffsetMinutes;

    public DiaryAlbumService(AlbumStore album, FamilyService familyService, Clock clock,
                             @Value("${app.album.tz-offset-minutes:480}") int tzOffsetMinutes) {
        DiaryPeriods.validateTzOffset(tzOffsetMinutes);
        this.album = album;
        this.familyService = familyService;
        this.clock = clock;
        this.tzOffsetMinutes = tzOffsetMinutes;
    }

    /**
     * 图流的一页。
     *
     * @param month 可选。传了只看这个月（"按年月跳转"），不传则是整条时间流——
     *              前端按月折叠成宫格，所以首屏与滚动加载都走同一条路径
     */
    public AlbumPage page(long userId, long familyId, Long childId, String month,
                          Long cursorTime, Long cursorDiaryId, Integer cursorSortNo, Integer limit) {
        // 读操作不要求家庭 writable：冷静期里成员仍要能看到已有照片（07 §2.2）
        familyService.requireMember(familyId, userId, false);
        if (childId != null) {
            familyService.requireChild(familyId, childId);
        }

        Long from = null;
        Long to = null;
        if (month != null && !month.isBlank()) {
            long[] bounds = DiaryPeriods.monthBounds(month, tzOffsetMinutes);
            from = bounds[0];
            to = bounds[1];
        }

        int size = pageSize(limit);
        List<AlbumImage> images = album.pageImages(familyId, userId, childId, from, to,
                cursorTime, cursorDiaryId, cursorSortNo, tzOffsetMinutes, size);

        // 满页才可能还有：返回不足 size 条就一定到底了。这一条判少了会让前端永久显示"加载中"，
        // 判多了只是多打一次空请求——两边代价不对称，所以宁可按"可能还有"来。
        boolean hasMore = images.size() >= size;
        AlbumCursor next = null;
        if (hasMore) {
            AlbumImage last = images.get(images.size() - 1);
            next = cursorOf(last);
        }
        return new AlbumPage(images, next, hasMore);
    }

    /**
     * 月份索引（含每月准确张数与封面）。
     *
     * <p>与 {@link #page} 分开而不是合成一次查询：宫格首屏只需要"每月多少张"这一行行摘要，
     * 而图片本身要按 60 张一页慢慢滚。合成一个接口等于首屏必须选一个折中值——
     * 要么月份摘要被截断（"还有 3 个月没显示"），要么首屏拉了 600 张图。
     */
    public List<AlbumMonth> months(long userId, long familyId, Long childId, Integer limit) {
        familyService.requireMember(familyId, userId, false);
        if (childId != null) {
            familyService.requireChild(familyId, childId);
        }
        return album.listMonths(familyId, userId, childId, tzOffsetMinutes, monthPageSize(limit));
    }

    /**
     * 「历史上的今天」摘要：当前范围往年同月日的张数 + 最多 3 张封面。
     *
     * <p>「今天」按 {@code app.album.tz-offset-minutes} 取本地日期，与日记 /on-this-day 同源。
     * 张数为 0 时 {@code coverUrls} 为空数组，前端据此整条不渲染入口。
     */
    public AlbumTodaySummary todaySummary(long userId, long familyId, Long childId) {
        familyService.requireMember(familyId, userId, false);
        if (childId != null) {
            familyService.requireChild(familyId, childId);
        }
        DiaryPeriods.Today today = DiaryPeriods.today(tzOffsetMinutes, clock.millis());
        return album.todaySummary(familyId, userId, childId, today.getMonthDay(), today.getTodayStart(),
                tzOffsetMinutes, TODAY_SUMMARY_COVERS);
    }

    /**
     * 「历史上的今天」图片流：往年同月日（不含今天），游标三元组分页同 {@link #page}。
     */
    public AlbumTodayPage today(long userId, long familyId, Long childId,
                                Long cursorTime, Long cursorDiaryId, Integer cursorSortNo,
                                Integer limit) {
        familyService.requireMember(familyId, userId, false);
        if (childId != null) {
            familyService.requireChild(familyId, childId);
        }
        DiaryPeriods.Today today = DiaryPeriods.today(tzOffsetMinutes, clock.millis());
        int size = pageSize(limit);
        List<AlbumTodayImage> images = album.todayImages(familyId, userId, childId,
                today.getMonthDay(), today.getTodayStart(),
                cursorTime, cursorDiaryId, cursorSortNo, tzOffsetMinutes, size);

        boolean hasMore = images.size() >= size;
        AlbumCursor next = null;
        if (hasMore) {
            AlbumTodayImage last = images.get(images.size() - 1);
            next = cursorOf(last.postTime(), last.diaryId(), last.sortNo());
        }
        return new AlbumTodayPage(images, next, hasMore);
    }

    /** 一页图片 + 下一页游标。{@code hasMore=false} 时 {@code nextCursor} 恒为 null。 */
    public record AlbumPage(List<AlbumImage> images, AlbumCursor nextCursor, boolean hasMore) {
    }

    /** 「历史上的今天」一页图片 + 下一页游标。字段语义与 {@link AlbumPage} 一致。 */
    public record AlbumTodayPage(List<AlbumTodayImage> images, AlbumCursor nextCursor, boolean hasMore) {
    }

    /** 下一页的起点：{@code (postTime, diaryId, sortNo)} 三元组，交给前端原样回传。 */
    public record AlbumCursor(long time, long diaryId, int sortNo) {
    }

    private static AlbumCursor cursorOf(AlbumImage last) {
        // 游标里的 sortNo 是"这一张"，下一页条件取 sort_no > 它，所以同一条日记的后续图不会被跳过
        return cursorOf(last.postTime(), last.diaryId(), last.sortNo());
    }

    private static AlbumCursor cursorOf(long time, long diaryId, int sortNo) {
        return new AlbumCursor(time, diaryId, sortNo);
    }

    private static int pageSize(Integer limit) {
        return limit == null || limit <= 0 ? DEFAULT_PAGE_SIZE : Math.min(limit, MAX_PAGE_SIZE);
    }

    private static int monthPageSize(Integer limit) {
        return limit == null || limit <= 0 ? DEFAULT_MONTHS : Math.min(limit, MAX_MONTHS);
    }
}
