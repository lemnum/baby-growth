package io.github.lemnum.growth.adaptor.controller;

import io.github.lemnum.growth.adaptor.web.ApiResponse;
import io.github.lemnum.growth.application.diary.DiaryInteractionService;
import io.github.lemnum.growth.application.model.Views.CommentView;
import io.github.lemnum.growth.application.model.Views.LikeItem;
import io.github.lemnum.growth.application.model.Views.LikeState;
import java.util.List;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 互动：点赞、评论（03 §3、§2.4）。
 *
 * <p>挂在 {@code /diaries/{diaryId}} 下而不是做成全局的 {@code /likes}、
 * {@code /comments}：互动永远属于某条日记，路径上带着它就等于每次请求都顺手做了
 * "这条日记属于哪个家庭"的自解释，也不用再在请求体里传一个可以被伪造的 diaryId。
 *
 * <p>与 {@link DiaryController} 共用前缀不冲突：这里的路径都比它多一段
 * （{@code /like}、{@code /comments/{commentId}}），Spring 不会把 {@code like}
 * 当成 {@code diaryId} 解析。
 *
 * <p><b>点赞用 POST/DELETE 而不是 POST + {@code {liked:true}}</b>：语义自解释，
 * 且两者都是幂等的——弱网重发 POST 得到"已赞"，重发 DELETE 得到"未赞"，
 * 都不需要客户端拿一个 token 去防重。
 */
@RestController
@RequestMapping("/api/families/{familyId}/diaries/{diaryId}")
public class DiaryInteractionController {

    private final DiaryInteractionService interactionService;

    public DiaryInteractionController(DiaryInteractionService interactionService) {
        this.interactionService = interactionService;
    }

    /**
     * 发评论入参。
     *
     * @param contentType    {@code emoji}（V1 前端唯一开放）/ {@code text}；缺省按 {@code text}
     * @param quoteCommentId 引用的评论 id，可空
     */
    public record PostCommentRequest(String contentType, String content, Long quoteCommentId) {
    }

    /** 点赞。重复调用返回 200 且 {@code liked=true}，前端不必自己防重。 */
    @PostMapping("/like")
    public ApiResponse<LikeState> like(@RequestAttribute("currentUserId") long userId,
                                       @PathVariable long familyId,
                                       @PathVariable long diaryId) {
        return ApiResponse.ok(interactionService.like(userId, familyId, diaryId));
    }

    /** 取消点赞。本来没赞也返回 200 且 {@code liked=false}。 */
    @DeleteMapping("/like")
    public ApiResponse<LikeState> unlike(@RequestAttribute("currentUserId") long userId,
                                         @PathVariable long familyId,
                                         @PathVariable long diaryId) {
        return ApiResponse.ok(interactionService.unlike(userId, familyId, diaryId));
    }

    /**
     * 点赞人列表。
     *
     * <p>不分页：一个家庭的成员上限是 20（{@code max_family_members}），
     * 加上已退出成员也不会超过几十人，一次全给比给个游标更省事。
     */
    @GetMapping("/likes")
    public ApiResponse<List<LikeItem>> likes(@RequestAttribute("currentUserId") long userId,
                                             @PathVariable long familyId,
                                             @PathVariable long diaryId) {
        return ApiResponse.ok(interactionService.likes(userId, familyId, diaryId));
    }

    /** 评论列表：升序游标（早的在上面），与时间轴同构，前端分页代码可以照抄。 */
    @GetMapping("/comments")
    public ApiResponse<List<CommentView>> comments(@RequestAttribute("currentUserId") long userId,
                                                   @PathVariable long familyId,
                                                   @PathVariable long diaryId,
                                                   @RequestParam(required = false) Long childId,
                                                   @RequestParam(required = false) Long cursorTime,
                                                   @RequestParam(required = false) Long cursorId,
                                                   @RequestParam(required = false) Integer limit) {
        return ApiResponse.ok(interactionService.comments(userId, familyId, diaryId, childId,
                cursorTime, cursorId, limit));
    }

    /**
     * 发评论。
     *
     * <p>响应里带 {@code commentCount}：前端本地已经 +1 过一次，用权威值覆盖，
     * 避免"连发两条只加了 1"这种本地估算错误一路带到下次打开。
     */
    @PostMapping("/comments")
    public ApiResponse<DiaryInteractionService.CommentCreated> postComment(
            @RequestAttribute("currentUserId") long userId,
            @PathVariable long familyId,
            @PathVariable long diaryId,
            @RequestParam(required = false) Long childId,
            @RequestBody PostCommentRequest request) {
        return ApiResponse.ok(interactionService.postComment(userId, familyId, diaryId,
                request.contentType(), request.content(), request.quoteCommentId(), childId));
    }

    /** 删评论：创建者删任何，其他人只能删自己的且受 {@code comment.delete.own} 约束。 */
    @DeleteMapping("/comments/{commentId}")
    public ApiResponse<DiaryInteractionService.CommentRemoved> deleteComment(
            @RequestAttribute("currentUserId") long userId,
            @PathVariable long familyId,
            @PathVariable long diaryId,
            @PathVariable long commentId) {
        return ApiResponse.ok(interactionService.deleteComment(userId, familyId, diaryId, commentId));
    }
}
