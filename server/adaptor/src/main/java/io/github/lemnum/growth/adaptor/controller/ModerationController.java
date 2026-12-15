package io.github.lemnum.growth.adaptor.controller;

import io.github.lemnum.growth.adaptor.web.ApiResponse;
import io.github.lemnum.growth.application.model.Views.ModerationDecision;
import io.github.lemnum.growth.application.model.Views.ModerationDetail;
import io.github.lemnum.growth.application.model.Views.ModerationPage;
import io.github.lemnum.growth.application.moderation.ModerationService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 人工审核工作台（小程序「我的 → 内容审核」）。
 *
 * <p>路径用 {@code moderation} 而不是 {@code audit}：{@code /api/admin/audit-logs} 已经在
 * 那儿了，两个 "audit" 混在日志与配置里，排查时几乎必然看错。
 *
 * <p>权限由用例层判定（{@code diary.audit.manual}），<b>不在这里按路径前缀拦</b>：
 * 与 {@code AdminController} 同一个理由——"审核"是一组能力而不是一条路径，
 * 将来可能出现"审核员也能看统计"，路径级拦截就得写例外表。
 */
@RestController
@RequestMapping("/api/moderation")
public class ModerationController {

    private final ModerationService moderation;

    public ModerationController(ModerationService moderation) {
        this.moderation = moderation;
    }

    /** {@code reason} 只有 reject 时必填，服务端会再判一次（前端那一次只为省一次往返）。 */
    public record DecisionRequest(String decision, String reason) {
    }

    /**
     * 待审列表。
     *
     * @param status     {@code all}（默认）/ {@code rejected} / {@code pending}
     * @param cursorTime 上一页最后一条的 {@code postTime}
     * @param cursorId   上一页最后一条的 {@code diaryId}
     * @param limit      默认 20，上限 50
     */
    @GetMapping("/diaries")
    public ApiResponse<ModerationPage> diaries(@RequestAttribute("currentUserId") long auditorId,
                                               @RequestParam(required = false) String status,
                                               @RequestParam(required = false) Long cursorTime,
                                               @RequestParam(required = false) Long cursorId,
                                               @RequestParam(defaultValue = "0") int limit) {
        return ApiResponse.ok(moderation.list(auditorId, status, cursorTime, cursorId, limit));
    }

    @GetMapping("/diaries/{id}")
    public ApiResponse<ModerationDetail> detail(@RequestAttribute("currentUserId") long auditorId,
                                                @PathVariable("id") long diaryId) {
        return ApiResponse.ok(moderation.detail(auditorId, diaryId));
    }

    /**
     * 一键通过 / 拒绝。冲突（别人刚审完）返回 {@code 409/5018}，前端刷新列表即可，不重试。
     */
    @PostMapping("/diaries/{id}/decision")
    public ApiResponse<ModerationDecision> decide(@RequestAttribute("currentUserId") long auditorId,
                                                  @PathVariable("id") long diaryId,
                                                  @RequestBody DecisionRequest request) {
        return ApiResponse.ok(moderation.decide(auditorId, diaryId,
                request == null ? null : request.decision(),
                request == null ? null : request.reason()));
    }
}
