package io.github.lemnum.growth.application.port;

import io.github.lemnum.growth.application.model.Views.AlbumImage;
import io.github.lemnum.growth.application.model.Views.AlbumMonth;
import io.github.lemnum.growth.application.model.Views.AlbumTodayImage;
import io.github.lemnum.growth.application.model.Views.AlbumTodaySummary;
import java.util.List;

/**
 * 相册的出站端口：{@code diary} × {@code diary_image} × {@code file_asset} 三张表的只读投影。
 *
 * <p><b>为什么不塞进 {@link DiaryStore}</b>：两者的读模型没有一处重合。日记的读模型是
 * "一条记录一行"，相册是"一张图一行、跨日记"；日记的排序单位是 {@code (post_time, id)}，
 * 相册是 {@code (post_time, diary_id, sort_no)}。合在一起迟早有人拿时间轴的游标去翻相册，
 * 表现为"翻到第二页开始重复"——因为同一秒里的多条日记共用游标值。
 *
 * <p>本端口<b>只有读</b>：相册不产生自己的数据，所有写入都在日记与文件两个域里。
 */
public interface AlbumStore {

    /**
     * 月份索引，{@code month} 倒序（最近的月份在最前）。
     *
     * <p>时区偏移由调用方传入而不是写死在 SQL 里：{@code post_time} 是 UTC 毫秒，
     * 分月必须换算成用户看到的本地时间。偏移一旦写死在两处（这里算 month、用例算分页边界），
     * 迟早有一处被改，表现为"某个月的列表比标题上的数字少几条"。
     *
     * @param childId         为空表示整个家庭（所有宝宝）的相册
     * @param tzOffsetMinutes 本地时区相对 UTC 的分钟数（东八区为 480）
     * @param limit           最多返回几个月，防止用了十年的家庭一次拉出 120 个月
     */
    List<AlbumMonth> listMonths(long familyId, long viewerUserId, Long childId,
                                int tzOffsetMinutes, int limit);

    /**
     * 图片流，游标分页。
     *
     * <p>游标是三元组 {@code (postTime, diaryId, sortNo)}，缺一不可：
     * 一条日记最多 9 张图，只用 {@code (postTime, diaryId)} 会让同一条日记的第 2–9 张
     * 在翻页时永远被跳过（它们与前一张的游标值完全相同）。
     *
     * <p>可见性与时间轴<b>逐字一致</b>（{@code audit_status='pass' OR 作者本人}），
     * 这不是巧合而是硬要求：相册是"把日记里的图铺开"，能看到的图必须与能读到的那条日记完全相同。
     * 少写这一条不会报错，只会让<b>审核驳回的图出现在全家人的相册里</b>。
     *
     * @param fromMillis 区间下界（含），按本地月的月初算出；<b>null 表示不限制</b>（整条时间流）
     * @param toMillis   区间上界（不含），下一个月月初；null 同上
     */
    List<AlbumImage> pageImages(long familyId, long viewerUserId, Long childId,
                                Long fromMillis, Long toMillis,
                                Long cursorTime, Long cursorDiaryId, Integer cursorSortNo,
                                int tzOffsetMinutes, int limit);

    /**
     * 相册「历史上的今天」摘要：当前范围往年同月日的张数 + 最多 {@code coverLimit} 张封面。
     *
     * <p>可见性、活图过滤与 {@link #pageImages} 逐字同源，且日期条件必须与 {@link #todayImages} 同源：
     * 少写一条就会出现"横幅写 9 张、点进去 8 张"。
     *
     * @param monthDay   本地 {@code MM-dd}
     * @param todayStart 本地今天 00:00 的 UTC 毫秒；{@code post_time < todayStart} 排除今天
     */
    AlbumTodaySummary todaySummary(long familyId, long viewerUserId, Long childId,
                                   String monthDay, long todayStart,
                                   int tzOffsetMinutes, int coverLimit);

    /**
     * 相册「历史上的今天」图片流：往年同月日（不含今天），游标三元组分页同相册。
     *
     * <p>可见性与时间轴、相册逐字一致；只出活图（日记未删、文件 {@code status='normal'}）。
     */
    List<AlbumTodayImage> todayImages(long familyId, long viewerUserId, Long childId,
                                      String monthDay, long todayStart,
                                      Long cursorTime, Long cursorDiaryId, Integer cursorSortNo,
                                      int tzOffsetMinutes, int limit);
}
