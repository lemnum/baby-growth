package com.babygrowth.adaptor.controller;

import com.babygrowth.adaptor.web.ApiResponse;
import com.babygrowth.application.diary.DiaryService;
import com.babygrowth.application.model.Views.DiaryCard;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 成长日记：发布 + 时间轴（游标分页）。 */
@RestController
@RequestMapping("/api/families/{familyId}/diaries")
public class DiaryController {

    private final DiaryService diaryService;

    public DiaryController(DiaryService diaryService) {
        this.diaryService = diaryService;
    }

    public record PostDiaryRequest(long childId, String title, String content,
                                   Integer imageCount, Long postTime, String requestId) {
    }

    @PostMapping
    public ApiResponse<Map<String, Long>> post(@RequestAttribute("currentUserId") long userId,
                                               @PathVariable long familyId,
                                               @RequestBody PostDiaryRequest request) {
        long diaryId = diaryService.post(userId, familyId, request.childId(), request.title(),
                request.content(), request.imageCount() == null ? 0 : request.imageCount(),
                request.postTime(), request.requestId());
        return ApiResponse.ok(Map.of("diaryId", diaryId));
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
}
