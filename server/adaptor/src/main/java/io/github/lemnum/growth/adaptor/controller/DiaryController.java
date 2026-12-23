package io.github.lemnum.growth.adaptor.controller;

import io.github.lemnum.growth.adaptor.web.ApiResponse;
import io.github.lemnum.growth.application.diary.DiaryAlbumService;
import io.github.lemnum.growth.application.diary.DiaryService;
import io.github.lemnum.growth.application.model.Views.AlbumMonth;
import io.github.lemnum.growth.application.model.Views.AlbumTodaySummary;
import io.github.lemnum.growth.application.model.Views.DeletedDiaryView;
import io.github.lemnum.growth.application.model.Views.DiaryCalendarDay;
import io.github.lemnum.growth.application.model.Views.DiaryCard;
import io.github.lemnum.growth.application.model.Views.DiaryLocation;
import io.github.lemnum.growth.application.model.Views.DiaryView;
import java.util.List;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 成长日记：发布、详情、编辑、删除、时间轴。
 *
 * <p>全部挂在家庭下：{@code familyId} 进路径既能先做家庭级鉴权（拦掉 ID 遍历），
 * 也让"一条日记属于哪个家庭"在 URL 上自解释，不用前端猜。
 *
 * <p>{@code /deleted} 是字面量路径，与 {@code /{diaryId}} 同时存在时 Spring 会优先匹配字面量，
 * 不会把 "deleted" 当成 id 去解析（真解析了也只会得到一个 400）。
 */
@RestController
@RequestMapping("/api/families/{familyId}/diaries")
public class DiaryController {

    private final DiaryService diaryService;
    private final DiaryAlbumService albumService;

    public DiaryController(DiaryService diaryService, DiaryAlbumService albumService) {
        this.diaryService = diaryService;
        this.albumService = albumService;
    }

    /**
     * 发布入参。
     *
     * <p><b>没有 {@code imageCount}</b>：图片数量由 {@code fileIds} 的长度决定。
     * 让前端自己报数量，就会出现"说 3 张、实际 0 张"的记录——列表页显示三个图位，
     * 点进去一个图都没有，而且没有任何接口能修。数量必须是服务端从图里数出来的。
     *
     * <p>老客户端传 {@code imageCount} 会被 Jackson 直接忽略（不报错），
     * 但因为它没有 {@code fileIds}，日记会变成纯文字——这是这次改契约唯一
     * 会"静默变样"的地方，所以 {@code docs/api/diary.md} 里把它标成了破坏性变更。
     */
    public record PostDiaryRequest(Long childId, List<Long> childIds, String title, String content,
                                   List<Long> fileIds, Long postTime,
                                   DiaryLocation location, String requestId) {
    }

    /**
     * 编辑入参。
     *
     * <p>{@code title} / {@code content} 是**整包替换**，不传等于清空；
     * {@code fileIds} 语义不同：<b>不传（null）= 图片不动</b>，传空数组 = 把图全删掉。
     * 图片是整组状态，按"不传即清空"处理会让一次字段名写错就把九张图删光。
     *
     * <p>传了 {@code fileIds} 就是整组替换：数组顺序即展示顺序，被移走的图解绑后由孤儿清理收走。
     *
     * <p>{@code postTime} 是这条记录算哪一天（毫秒时间戳）：<b>不传 = 不改</b>。
     * 与 {@code title} 的"不传即清空"刻意不同——日期漏传一次就把记录挪到今天，
     * 是那种"看着像成功、事后才发现时间轴乱了"的错误。晚于当前时间得 1012。
     */
    public record UpdateDiaryRequest(String title, String content, List<Long> fileIds, Long postTime,
                                     DiaryLocation location, List<Long> childIds) {
    }

    /**
     * 发布：新客户端传 {@code childIds}（多选宝宝），老客户端只传 {@code childId}（单选）。
     * 同时传时以 {@code childIds} 为准；两者都没传由用例层报 400/1000。
     */
    @PostMapping
    public ApiResponse<DiaryService.PostResult> post(@RequestAttribute("currentUserId") long userId,
                                                     @PathVariable long familyId,
                                                     @RequestBody PostDiaryRequest request) {
        List<Long> childIds = request.childIds() != null
                ? request.childIds()
                : (request.childId() == null ? null : List.of(request.childId()));
        return ApiResponse.ok(diaryService.post(userId, familyId, childIds, request.title(),
                request.content(), request.fileIds(), request.postTime(), request.location(),
                request.requestId()));
    }

    /**
     * 时间轴。
     *
     * <p>{@code month}/{@code day} 是可选的本地时间筛选（"跳到某个月 / 某一天"）：
     * 服务端按 {@code app.album.tz-offset-minutes} 换算边界，前端不要自己算时间戳。
     * 两者只能传一个（同时传回 400/1000）。
     *
     * @param cursorTime 上一页最后一条的 postTime；与 cursorId 一起构成游标，缺省表示第一页
     */
    @GetMapping
    public ApiResponse<List<DiaryCard>> timeline(@RequestAttribute("currentUserId") long userId,
                                                 @PathVariable long familyId,
                                                 @RequestParam long childId,
                                                 @RequestParam(required = false) String month,
                                                 @RequestParam(required = false) String day,
                                                 @RequestParam(required = false) Long cursorTime,
                                                 @RequestParam(required = false) Long cursorId,
                                                 @RequestParam(required = false) Integer limit) {
        return ApiResponse.ok(diaryService.timeline(userId, familyId, childId, month, day,
                cursorTime, cursorId, limit));
    }

    /**
     * 归档日历：有记录的本地日 + 准确条数（倒序）。
     *
     * <p>首页「找日记」弹层的年/月/日三级索引都从这一份数据分组出来，不另开月份索引接口。
     */
    @GetMapping("/calendar")
    public ApiResponse<List<DiaryCalendarDay>> calendar(@RequestAttribute("currentUserId") long userId,
                                                        @PathVariable long familyId,
                                                        @RequestParam long childId) {
        return ApiResponse.ok(diaryService.calendar(userId, familyId, childId));
    }

    /**
     * 关键词搜索：标题或正文包含 {@code q}，游标分页同时间轴。
     *
     * <p>空关键词 / 超过 50 字回 400/1000——不做"空关键词返回全部记录"的兜底。
     */
    @GetMapping("/search")
    public ApiResponse<List<DiaryCard>> search(@RequestAttribute("currentUserId") long userId,
                                               @PathVariable long familyId,
                                               @RequestParam long childId,
                                               @RequestParam(required = false) String q,
                                               @RequestParam(required = false) Long cursorTime,
                                               @RequestParam(required = false) Long cursorId,
                                               @RequestParam(required = false) Integer limit) {
        return ApiResponse.ok(diaryService.search(userId, familyId, childId, q,
                cursorTime, cursorId, limit));
    }

    /**
     * 历史上的今天：同月同日的记录，按时间倒序（最多 50 条），{@code DiaryCard} 裸数组。
     *
     * <p>不传 {@code diaryId}：以"今天"为锚点，只列往年同日（不含今天）。
     * 传 {@code diaryId}（日记详情「历史上的这一天」入口）：以那条日记的本地月日为锚点，
     * 列同一宝宝、同月同日的其他日记——排除它自己，同样不含今天。
     */
    @GetMapping("/on-this-day")
    public ApiResponse<List<DiaryCard>> onThisDay(@RequestAttribute("currentUserId") long userId,
                                                  @PathVariable long familyId,
                                                  @RequestParam long childId,
                                                  @RequestParam(required = false) Long diaryId) {
        return ApiResponse.ok(diaryService.onThisDay(userId, familyId, childId, diaryId));
    }

    /**
     * 详情。
     *
     * <p>{@code childId} 可空：从哪个宝宝首页点进来的——若这条日记关联了该宝宝，
     * 称谓 / 生日按这个宝宝算；不传或不在关联内回落主归属。
     * 响应里的 {@code canEdit}/{@code canDelete} 是服务端算好的，前端别自己判。
     */
    @GetMapping("/{diaryId}")
    public ApiResponse<DiaryView> detail(@RequestAttribute("currentUserId") long userId,
                                         @PathVariable long familyId,
                                         @PathVariable long diaryId,
                                         @RequestParam(required = false) Long childId) {
        return ApiResponse.ok(diaryService.detail(userId, familyId, diaryId, childId));
    }

    /**
     * 编辑：文字、图片、日子、关联宝宝都可以改。用 PUT 而不是 PATCH —— 语义是整包替换，
     * 避免"传 null 算不算修改"的歧义。{@code childIds} 不传 = 关联不动；传了就整包替换。
     */
    @PutMapping("/{diaryId}")
    public ApiResponse<DiaryView> update(@RequestAttribute("currentUserId") long userId,
                                         @PathVariable long familyId,
                                         @PathVariable long diaryId,
                                         @RequestBody UpdateDiaryRequest request) {
        return ApiResponse.ok(diaryService.update(userId, familyId, diaryId,
                request.title(), request.content(), request.fileIds(), request.postTime(),
                request.location(), request.childIds()));
    }

    /**
     * 最近删除（回收站）。
     *
     * <p>游标是 {@code (deletedAt, id)}，与时间轴同构，前端分页代码可以照抄。
     * 只返回还没到期的记录——过期的恢复不了，留在列表里就是个点了报错的死按钮。
     */
    @GetMapping("/deleted")
    public ApiResponse<List<DeletedDiaryView>> deleted(
            @RequestAttribute("currentUserId") long userId,
            @PathVariable long familyId,
            @RequestParam(required = false) Long cursorDeletedAt,
            @RequestParam(required = false) Long cursorId,
            @RequestParam(required = false) Integer limit) {
        return ApiResponse.ok(diaryService.recentlyDeleted(userId, familyId,
                cursorDeletedAt, cursorId, limit));
    }

    /**
     * 恢复。
     *
     * <p>返回 {@code missingImages}：文件已经到期被清理的图片序号，前端按位置留灰格。
     * 权限与删除严格对称，不能恢复的那条 {@code canRestore=false}，前端别把这个按钮画出来。
     */
    @PostMapping("/{diaryId}/restore")
    public ApiResponse<DiaryService.RestoreResult> restore(
            @RequestAttribute("currentUserId") long userId,
            @PathVariable long familyId,
            @PathVariable long diaryId) {
        return ApiResponse.ok(diaryService.restore(userId, familyId, diaryId));
    }

    /**
     * 清空回收站（仅创建者）→ {@code {diaries, files}}。
     *
     * <p>用 {@code DELETE /deleted} 而不是 {@code /deleted/empty}：语义是"删掉这个集合"，
     * 与 {@code DELETE /diaries/{id}}（删一条）同构。
     *
     * <p>记录立刻从列表消失、也恢复不了；图片由后台清理任务删盘。
     */
    @DeleteMapping("/deleted")
    public ApiResponse<DiaryService.EmptyResult> emptyRecycleBin(
            @RequestAttribute("currentUserId") long userId,
            @PathVariable long familyId) {
        return ApiResponse.ok(diaryService.emptyRecycleBin(userId, familyId));
    }

    /** 删除（进回收站）。重复删返回 404/4006，不做"删了也 200"的伪幂等。 */
    @DeleteMapping("/{diaryId}")
    public ApiResponse<DiaryService.DeleteResult> delete(@RequestAttribute("currentUserId") long userId,
                                                         @PathVariable long familyId,
                                                         @PathVariable long diaryId) {
        return ApiResponse.ok(diaryService.delete(userId, familyId, diaryId));
    }

    // ------------------------------------------------------------------ 相册

    /**
     * 相册图流（按月折叠成宫格）。
     *
     * <p>一块数据两处用：不传 {@code month} 是首屏与滚动加载（整条时间流），
     * 传了就是"按年月跳转"（只出这个月）。
     *
     * <p>{@code month} 是 <b>本地月</b>（{@code yyyy-MM}），不是 UTC 月——服务端按
     * {@code app.album.tz-offset-minutes} 换算。前端不要自己算边界再传时间戳：
     * 那是两套时区算法，月末月初必错一格。
     */
    @GetMapping("/album")
    public ApiResponse<DiaryAlbumService.AlbumPage> album(
            @RequestAttribute("currentUserId") long userId,
            @PathVariable long familyId,
            @RequestParam(required = false) Long childId,
            @RequestParam(required = false) String month,
            @RequestParam(required = false) Long cursorTime,
            @RequestParam(required = false) Long cursorDiaryId,
            @RequestParam(required = false) Integer cursorSortNo,
            @RequestParam(required = false) Integer limit) {
        return ApiResponse.ok(albumService.page(userId, familyId, childId, month,
                cursorTime, cursorDiaryId, cursorSortNo, limit));
    }

    /**
     * 月份索引：每月准确张数 + 封面。
     *
     * <p>张数必须由这里给，不能让前端数已加载的图：滚动到一半时数出来的数一定偏小，
     * 用户看到"11 月 12 张"点进去却有 42 张，会觉得相册丢了东西。
     */
    @GetMapping("/album/months")
    public ApiResponse<List<AlbumMonth>> albumMonths(
            @RequestAttribute("currentUserId") long userId,
            @PathVariable long familyId,
            @RequestParam(required = false) Long childId,
            @RequestParam(required = false) Integer limit) {
        return ApiResponse.ok(albumService.months(userId, familyId, childId, limit));
    }

    /**
     * 相册「历史上的今天」摘要：往年同月日的张数 + 最多 3 张封面。
     *
     * <p>{@code count=0} 时前端整条入口不渲染（不是错误态）；"今天"由服务端按
     * {@code app.album.tz-offset-minutes} 取本地日期，客户端不传日期。
     */
    @GetMapping("/album/on-this-day/summary")
    public ApiResponse<AlbumTodaySummary> albumTodaySummary(
            @RequestAttribute("currentUserId") long userId,
            @PathVariable long familyId,
            @RequestParam(required = false) Long childId) {
        return ApiResponse.ok(albumService.todaySummary(userId, familyId, childId));
    }

    /**
     * 相册「历史上的今天」图片流：往年同月日（不含今天），按 {@code post_time DESC, diary_id DESC, sort_no}
     * 排序，游标三元组与 {@code /album} 完全一致。
     *
     * <p>每张带 {@code day}（本地日）与 {@code dayTotal}（该日准确张数，翻页不变）。
     */
    @GetMapping("/album/on-this-day")
    public ApiResponse<DiaryAlbumService.AlbumTodayPage> albumToday(
            @RequestAttribute("currentUserId") long userId,
            @PathVariable long familyId,
            @RequestParam(required = false) Long childId,
            @RequestParam(required = false) Long cursorTime,
            @RequestParam(required = false) Long cursorDiaryId,
            @RequestParam(required = false) Integer cursorSortNo,
            @RequestParam(required = false) Integer limit) {
        return ApiResponse.ok(albumService.today(userId, familyId, childId,
                cursorTime, cursorDiaryId, cursorSortNo, limit));
    }
}
