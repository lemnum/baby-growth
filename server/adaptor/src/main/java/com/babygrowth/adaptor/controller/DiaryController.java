package com.babygrowth.adaptor.controller;

import com.babygrowth.adaptor.web.ApiResponse;
import com.babygrowth.application.diary.DiaryService;
import com.babygrowth.application.model.Views.DiaryCard;
import com.babygrowth.application.model.Views.DiaryView;
import java.util.List;
import java.util.Map;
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
 */
@RestController
@RequestMapping("/api/families/{familyId}/diaries")
public class DiaryController {

    private final DiaryService diaryService;

    public DiaryController(DiaryService diaryService) {
        this.diaryService = diaryService;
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
    public record PostDiaryRequest(long childId, String title, String content,
                                   List<Long> fileIds, Long postTime, String requestId) {
    }

    /** 编辑入参：**两个字段都是完整替换**，不传等于清空。图片不可编辑（03 §5）。 */
    public record UpdateDiaryRequest(String title, String content) {
    }

    @PostMapping
    public ApiResponse<DiaryService.PostResult> post(@RequestAttribute("currentUserId") long userId,
                                                     @PathVariable long familyId,
                                                     @RequestBody PostDiaryRequest request) {
        return ApiResponse.ok(diaryService.post(userId, familyId, request.childId(), request.title(),
                request.content(), request.fileIds(), request.postTime(), request.requestId()));
    }

    /**
     * 时间轴。
     *
     * @param cursorTime 上一页最后一条的 postTime；与 cursorId 一起构成游标，缺省表示第一页
     */
    @GetMapping
    public ApiResponse<List<DiaryCard>> timeline(@RequestAttribute("currentUserId") long userId,
                                                 @PathVariable long familyId,
                                                 @RequestParam long childId,
                                                 @RequestParam(required = false) Long cursorTime,
                                                 @RequestParam(required = false) Long cursorId,
                                                 @RequestParam(required = false) Integer limit) {
        return ApiResponse.ok(diaryService.timeline(userId, familyId, childId, cursorTime, cursorId, limit));
    }

    /** 详情。响应里的 {@code canEdit}/{@code canDelete} 是服务端算好的，前端别自己判。 */
    @GetMapping("/{diaryId}")
    public ApiResponse<DiaryView> detail(@RequestAttribute("currentUserId") long userId,
                                         @PathVariable long familyId,
                                         @PathVariable long diaryId) {
        return ApiResponse.ok(diaryService.detail(userId, familyId, diaryId));
    }

    /** 编辑：只改标题与正文。用 PUT 而不是 PATCH —— 语义是整包替换，避免"传 null 算不算修改"的歧义。 */
    @PutMapping("/{diaryId}")
    public ApiResponse<DiaryView> update(@RequestAttribute("currentUserId") long userId,
                                         @PathVariable long familyId,
                                         @PathVariable long diaryId,
                                         @RequestBody UpdateDiaryRequest request) {
        return ApiResponse.ok(diaryService.update(userId, familyId, diaryId,
                request.title(), request.content()));
    }

    /** 删除（逻辑删除）。重复删返回 404/4006，不做"删了也 200"的伪幂等。 */
    @DeleteMapping("/{diaryId}")
    public ApiResponse<Map<String, Object>> delete(@RequestAttribute("currentUserId") long userId,
                                                   @PathVariable long familyId,
                                                   @PathVariable long diaryId) {
        diaryService.delete(userId, familyId, diaryId);
        return ApiResponse.ok(Map.of("diaryId", diaryId, "deleted", true));
    }
}
