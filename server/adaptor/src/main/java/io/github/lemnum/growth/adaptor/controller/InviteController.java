package io.github.lemnum.growth.adaptor.controller;

import io.github.lemnum.growth.adaptor.web.ApiResponse;
import io.github.lemnum.growth.application.family.InviteService;
import io.github.lemnum.growth.application.model.Views.InviteView;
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
 * 邀请：发出、撤销、接受、拒绝。
 *
 * <p>拆成两个前缀是刻意的：
 * <ul>
 *   <li>{@code /families/{id}/invites} 是<b>家庭视角</b>（创建者管自己发出去的邀请）</li>
 *   <li>{@code /invites} 是<b>个人视角</b>（我收到的邀请，跨家庭）</li>
 * </ul>
 * 全塞进家庭路径的话，"我收到的邀请"就得先知道自己被哪些家庭邀请了——而那正是它要查的东西。
 */
@RestController
@RequestMapping("/api")
public class InviteController {

    private final InviteService inviteService;

    public InviteController(InviteService inviteService) {
        this.inviteService = inviteService;
    }

    public record CreateInviteRequest(String inviteeType, String inviteeValue,
                                      String presetRole, Long childId, String remark) {
    }

    /**
     * 发起邀请（创建者）。{@code phone} 允许预邀请，{@code username}/{@code email} 必须已存在。
     *
     * <p>{@code remark} 可选：创建者顺手写的成员备注（只有创建者可见，最长 20 字，空白 = 不设备注），
     * 对方接受邀请时随新成员行落库。
     */
    @PostMapping("/families/{familyId}/invites")
    public ApiResponse<InviteService.CreateResult> create(
            @RequestAttribute("currentUserId") long userId,
            @PathVariable long familyId,
            @RequestBody CreateInviteRequest request) {
        return ApiResponse.ok(inviteService.create(userId, familyId,
                new InviteService.InviteRequest(request.inviteeType(), request.inviteeValue(),
                        request.presetRole(), request.childId(), request.remark())));
    }

    /**
     * 该家庭发出的邀请（创建者）。
     *
     * <p>{@code scope=pending}（默认）只给仍待处理且未过期的；{@code scope=all} 给近 30 天全部状态，
     * 即邀请回执——"对方接受了 / 拒绝了 / 过期了"。缺省仍按 pending，是为了让撤销按钮的可见性
     * 继续由服务端一处决定。
     */
    @GetMapping("/families/{familyId}/invites")
    public ApiResponse<List<InviteView>> listSent(@RequestAttribute("currentUserId") long userId,
                                                  @PathVariable long familyId,
                                                  @RequestParam(name = "scope", required = false)
                                                  String scope) {
        return ApiResponse.ok(inviteService.listSent(userId, familyId, scope));
    }

    /** 撤销邀请（创建者）。对方已经处理过就返回 409，不是静默成功。 */
    @DeleteMapping("/families/{familyId}/invites/{inviteId}")
    public ApiResponse<Void> revoke(@RequestAttribute("currentUserId") long userId,
                                    @PathVariable long familyId,
                                    @PathVariable long inviteId) {
        inviteService.revoke(userId, familyId, inviteId);
        return ApiResponse.ok();
    }

    /**
     * 我收到的待处理邀请（跨家庭）。
     *
     * <p>「我的」页的红点数量就是它的长度，所以这里不分页——一个人被邀请的家庭数是个位数。
     */
    @GetMapping("/invites/pending")
    public ApiResponse<List<InviteView>> pending(@RequestAttribute("currentUserId") long userId) {
        return ApiResponse.ok(inviteService.listMine(userId));
    }

    /** 接受邀请。重复接受 / 已被撤销 → 409；过期 → 404（列表里本就不该再有它）。 */
    @PostMapping("/invites/{inviteId}/accept")
    public ApiResponse<InviteService.AcceptResult> accept(@RequestAttribute("currentUserId") long userId,
                                                          @PathVariable long inviteId) {
        return ApiResponse.ok(inviteService.accept(userId, inviteId));
    }

    /** 拒绝邀请。拒绝不影响任何人，家庭处于冷静期也允许。 */
    @PostMapping("/invites/{inviteId}/reject")
    public ApiResponse<Void> reject(@RequestAttribute("currentUserId") long userId,
                                    @PathVariable long inviteId) {
        inviteService.reject(userId, inviteId);
        return ApiResponse.ok();
    }
}
