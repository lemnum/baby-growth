package io.github.lemnum.growth.adaptor.controller;

import io.github.lemnum.growth.adaptor.web.ApiResponse;
import io.github.lemnum.growth.application.family.ChildProfileService;
import io.github.lemnum.growth.application.family.FamilyDeletionService;
import io.github.lemnum.growth.application.family.FamilyService;
import io.github.lemnum.growth.application.family.MemberService;
import io.github.lemnum.growth.application.model.Views.ChildDetail;
import io.github.lemnum.growth.application.model.Views.FamilyDeletionView;
import io.github.lemnum.growth.application.model.Views.FamilyProfile;
import io.github.lemnum.growth.application.model.Views.MemberItem;
import io.github.lemnum.growth.application.model.Views.MyFamiliesView;
import io.github.lemnum.growth.application.model.Views.RolePermissionMatrix;
import io.github.lemnum.growth.application.model.Views.RolePermissionView;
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
import org.springframework.web.bind.annotation.RestController;

/** 家庭、成员、开关、宝宝档案、转让与删除。 */
@RestController
@RequestMapping("/api/families")
public class FamilyController {

    private final FamilyService familyService;
    private final MemberService memberService;
    private final FamilyDeletionService deletionService;
    private final ChildProfileService childProfileService;

    public FamilyController(FamilyService familyService, MemberService memberService,
                            FamilyDeletionService deletionService,
                            ChildProfileService childProfileService) {
        this.familyService = familyService;
        this.memberService = memberService;
        this.deletionService = deletionService;
        this.childProfileService = childProfileService;
    }

    public record CreateFamilyRequest(String name) {
    }

    /**
     * 改家庭名与封面。<b>整包替换</b>：{@code coverFileId} 不传 = 清除封面。
     *
     * <p>不要做成"只传要改的字段"的 PATCH：封面正好是"能不能清空"有歧义的字段，
     * 而"字段缺失"与"传了 null"在 JSON 里本来就分不清。
     */
    public record UpdateFamilyRequest(String name, Long coverFileId) {
    }

    public record AddChildRequest(String name, String gender, String birthday) {
    }

    /**
     * 编辑档案：整包替换（不传 = 清空，不是"保持原值"）。
     *
     * <p>头像/背景也在这一个请求里，理由同家庭名+封面：两个字段共用一张表单，
     * 拆成两个接口会让"改了名字但没传图片"变成"顺手把图片清空"。
     */
    public record UpdateChildRequest(String name, String gender, String birthday,
                                     Long avatarFileId, Long backgroundFileId,
                                     Double avatarFocusX, Double avatarFocusY, Double avatarZoom,
                                     Double backgroundFocusX, Double backgroundFocusY, Double backgroundZoom) {
    }

    /** 整包重排：childIds 的顺序就是新的展示顺序。 */
    public record ReorderChildrenRequest(List<Long> childIds) {
    }

    /**
     * 设置称谓。{@code relation} 传 null 或空串表示清除（显示"家庭成员"）。
     *
     * <p>用 body 而不是 query：称谓是中文，放 URL 里要做编码，而编码在两端都可能被漏做一次。
     */
    public record UpdateRelationRequest(String relation) {
    }

    /** 角色权限整包提交：一屏 3 角色 × 7 项一次改完。 */
    public record UpdateRolePermissionsRequest(List<RolePermissionView> permissions) {
    }

    /** 改成员角色：传 role_code，服务端按本家庭的角色表校验存在性。 */
    public record UpdateMemberRoleRequest(String roleCode) {
    }

    /**
     * 成员备注：只有创建者能写，只有创建者能看到。
     *
     * <p>空串 / 纯空白表示清除。不做独立的 DELETE 接口——"清空"和"改写"是同一种操作，
     * 分成两个接口只会让前端多一个"该调哪个"的分支。
     */
    public record UpdateMemberRemarkRequest(String remark) {
    }

    /** 转让：用 memberId 而不是 userId——同一账号重新加入会有新的成员行。 */
    public record TransferRequest(long targetMemberId) {
    }

    /**
     * 申请删除：{@code confirmName} 是防误触，必须与家庭名完全一致。
     *
     * <p>这个字段不能省成"再点一次确认"：输入名字这个动作足够慢，慢到能让人反应过来
     * 自己在做什么。几年照片一次误触全没，代价太高。
     */
    public record DeleteRequestBody(String confirmName) {
    }

    /**
     * 我的家庭列表（含每家的宝宝与配额）。
     *
     * <p>前端启动时唯一必须调的家庭接口：小程序重启后没有任何本地状态能推出 familyId，
     * 没有它就无法进入时间轴。返回整包而不是分页——一个用户的家庭数是个位数。
     */
    @GetMapping
    public ApiResponse<MyFamiliesView> list(@RequestAttribute("currentUserId") long userId) {
        return ApiResponse.ok(familyService.listMyFamilies(userId));
    }

    @PostMapping
    public ApiResponse<Map<String, Long>> create(@RequestAttribute("currentUserId") long userId,
                                                 @RequestBody CreateFamilyRequest request) {
        long familyId = familyService.createFamily(userId, request.name());
        return ApiResponse.ok(Map.of("familyId", familyId));
    }

    /**
     * 单个家庭的资料（改名/换封面页回填）。
     *
     * <p>与 {@code GET /api/families} 的分工：列表给"我有哪些家庭"（含每家的宝宝），
     * 这个给"这一家的名字、封面、我能不能改"。列表里也带 {@code coverUrl}，
     * 但那是给首页画底图用的，不带 {@code coverFileId}。
     */
    @GetMapping("/{familyId}")
    public ApiResponse<FamilyProfile> profile(@RequestAttribute("currentUserId") long userId,
                                              @PathVariable long familyId) {
        return ApiResponse.ok(familyService.profile(userId, familyId));
    }

    /**
     * 改家庭名与封面（仅创建者，且家庭未冻结）。
     *
     * <p>返回整包资料：改完名字与封面，页面不必再请求一次。
     */
    @PutMapping("/{familyId}")
    public ApiResponse<FamilyProfile> updateProfile(@RequestAttribute("currentUserId") long userId,
                                                    @PathVariable long familyId,
                                                    @RequestBody UpdateFamilyRequest request) {
        return ApiResponse.ok(familyService.updateProfile(userId, familyId,
                request.name(), request.coverFileId()));
    }

    @PostMapping("/{familyId}/children")
    public ApiResponse<Map<String, Long>> addChild(@RequestAttribute("currentUserId") long userId,
                                                   @PathVariable long familyId,
                                                   @RequestBody AddChildRequest request) {
        long childId = familyService.addChild(userId, familyId, request.name(),
                request.gender(), request.birthday());
        return ApiResponse.ok(Map.of("childId", childId));
    }

    /**
     * 宝宝档案详情（编辑页回填 + 称谓管理共用）。
     *
     * <p>一包里带三个 {@code can*} 与 {@code activeDiaryCount}：前端据此决定按钮亮不亮、
     * 灰着的时候旁边写什么。这三条规则各写一份到前端，迟早与后端漂移成"按钮亮着、点了 403"。
     */
    @GetMapping("/{familyId}/children/{childId}")
    public ApiResponse<ChildDetail> child(@RequestAttribute("currentUserId") long userId,
                                          @PathVariable long familyId,
                                          @PathVariable long childId) {
        return ApiResponse.ok(childProfileService.detail(userId, familyId, childId));
    }

    /**
     * 编辑宝宝档案。创建者恒可，家长/小孩受 {@code child.edit} 开关。
     *
     * <p>返回整包详情而不是 {@code {childId}}：改名之后"家人怎么称呼他"那一屏不用再请求一次。
     */
    @PutMapping("/{familyId}/children/{childId}")
    public ApiResponse<ChildDetail> updateChild(@RequestAttribute("currentUserId") long userId,
                                                @PathVariable long familyId,
                                                @PathVariable long childId,
                                                @RequestBody UpdateChildRequest request) {
        return ApiResponse.ok(childProfileService.update(userId, familyId, childId,
                request.name(), request.gender(), request.birthday(),
                request.avatarFileId(), request.backgroundFileId(),
                request.avatarFocusX(), request.avatarFocusY(), request.avatarZoom(),
                request.backgroundFocusX(), request.backgroundFocusY(), request.backgroundZoom()));
    }

    /**
     * 整包重排宝宝展示顺序。放在 {@code /children/order} 而不是 {@code /children/{childId}}：
     * 它改的是整个列表，不给单个档案一个"假装只改自己"的入口。
     */
    @PutMapping("/{familyId}/children/order")
    public ApiResponse<Map<String, Object>> reorderChildren(
            @RequestAttribute("currentUserId") long userId,
            @PathVariable long familyId,
            @RequestBody ReorderChildrenRequest request) {
        childProfileService.reorder(userId, familyId, request.childIds());
        return ApiResponse.ok(Map.of("childIds", request.childIds()));
    }

    /**
     * 申请删除宝宝档案（仅创建者）：置为待删除，7 天后自动移出家庭。
     *
     * <p>返回整包详情，前端据此立刻切换成"删除中"只读态。名下有活跃日记返回
     * {@code 403/3015}，message 带条数；重复申请返回 {@code 409/5016}。
     */
    @DeleteMapping("/{familyId}/children/{childId}")
    public ApiResponse<ChildDetail> deleteChild(@RequestAttribute("currentUserId") long userId,
                                                @PathVariable long familyId,
                                                @PathVariable long childId) {
        return ApiResponse.ok(childProfileService.delete(userId, familyId, childId));
    }

    /**
     * 撤销删除（仅创建者）：把待删除的宝宝恢复正常，倒计时作废。
     *
     * <p>不是"恢复档案"接口——档案从没被移出家庭，撤销只是清掉状态。
     */
    @PostMapping("/{familyId}/children/{childId}/cancel-delete")
    public ApiResponse<ChildDetail> cancelChildDelete(
            @RequestAttribute("currentUserId") long userId,
            @PathVariable long familyId,
            @PathVariable long childId) {
        return ApiResponse.ok(childProfileService.cancelDelete(userId, familyId, childId));
    }

    /**
     * 解绑小孩账号（仅创建者）。
     *
     * <p>返回整包详情：解绑会把那个账号请出家庭，"家人怎么称呼他"那一屏也少了一行，
     * 前端不用再请求一次。
     */
    @DeleteMapping("/{familyId}/children/{childId}/binding")
    public ApiResponse<ChildDetail> unbind(@RequestAttribute("currentUserId") long userId,
                                           @PathVariable long familyId,
                                           @PathVariable long childId) {
        return ApiResponse.ok(childProfileService.unbind(userId, familyId, childId));
    }

    /**
     * 设置某个家人对这个宝宝的称谓。
     *
     * <p>只有创建者能改，其他人（含自己那条）都是 403/3007（02 §S8 的收紧版）。
     * 清除称谓传 {@code {"relation": null}}，落库写 NULL 而不是空串。
     */
    @PutMapping("/{familyId}/children/{childId}/relations/{memberId}")
    public ApiResponse<ChildDetail> setRelation(@RequestAttribute("currentUserId") long userId,
                                                @PathVariable long familyId,
                                                @PathVariable long childId,
                                                @PathVariable long memberId,
                                                @RequestBody UpdateRelationRequest request) {
        return ApiResponse.ok(childProfileService.setRelation(userId, familyId, childId, memberId,
                request.relation()));
    }

    /**
     * 成员列表。
     *
     * <p>每家最多 20 人，不分页。{@code canRemove} 由服务端算好——创建者不能移除自己，
     * 也不该给"移除创建者"留一个点了必然 403 的按钮。
     */
    @GetMapping("/{familyId}/members")
    public ApiResponse<List<MemberItem>> members(@RequestAttribute("currentUserId") long userId,
                                                 @PathVariable long familyId) {
        return ApiResponse.ok(memberService.members(userId, familyId));
    }

    /** 移除成员（创建者）。被移除者的日记保留，他重新加入会是一条新的成员记录。 */
    @DeleteMapping("/{familyId}/members/{memberId}")
    public ApiResponse<Void> removeMember(@RequestAttribute("currentUserId") long userId,
                                          @PathVariable long familyId,
                                          @PathVariable long memberId) {
        memberService.removeMember(userId, familyId, memberId);
        return ApiResponse.ok();
    }

    /**
     * 主动退出。
     *
     * <p>用 {@code /leave} 而不是 {@code DELETE /members/me}：创建者没有退出路径，
     * 用 "me" 当标识会让人以为"创建者也能退出，只是后端拦了"。
     */
    @PostMapping("/{familyId}/leave")
    public ApiResponse<Void> leave(@RequestAttribute("currentUserId") long userId,
                                   @PathVariable long familyId) {
        memberService.leave(userId, familyId);
        return ApiResponse.ok();
    }

    /** 角色权限矩阵：任何成员都能看，前端据此决定按钮是否渲染。 */
    @GetMapping("/{familyId}/role-permissions")
    public ApiResponse<RolePermissionMatrix> rolePermissions(@RequestAttribute("currentUserId") long userId,
                                                             @PathVariable long familyId) {
        return ApiResponse.ok(memberService.rolePermissions(userId, familyId));
    }

    /** 角色权限整包更新（创建者）。返回更新后的全集，前端不必自己合并。 */
    @PutMapping("/{familyId}/role-permissions")
    public ApiResponse<RolePermissionMatrix> updateRolePermissions(
            @RequestAttribute("currentUserId") long userId,
            @PathVariable long familyId,
            @RequestBody UpdateRolePermissionsRequest request) {
        return ApiResponse.ok(memberService.updateRolePermissions(userId, familyId, request.permissions()));
    }

    /** 改成员角色（创建者）。创建者自己那一行不能改，只能走转让。 */
    @PutMapping("/{familyId}/members/{memberId}/role")
    public ApiResponse<Void> updateMemberRole(@RequestAttribute("currentUserId") long userId,
                                              @PathVariable long familyId,
                                              @PathVariable long memberId,
                                              @RequestBody UpdateMemberRoleRequest request) {
        memberService.updateMemberRole(userId, familyId, memberId, request.roleCode());
        return ApiResponse.ok();
    }

    /**
     * 写成员备注（仅创建者）。
     *
     * <p>为什么不并进"改角色"：备注不参与任何权限判断，谁都不该因为它拿到或失去能力；
     * 混进同一个接口会让审计里"改角色"这件事变得不可辨。
     */
    @PutMapping("/{familyId}/members/{memberId}/remark")
    public ApiResponse<Void> updateMemberRemark(@RequestAttribute("currentUserId") long userId,
                                                @PathVariable long familyId,
                                                @PathVariable long memberId,
                                                @RequestBody UpdateMemberRemarkRequest request) {
        memberService.setMemberRemark(userId, familyId, memberId, request.remark());
        return ApiResponse.ok();
    }

    // ------------------------------------------------------------ 转让 / 删除家庭

    /**
     * 转让创建者（仅创建者）。
     *
     * <p>"家庭角色不可变更"的唯一例外，所以是独立接口而不是改角色的 PUT——
     * 一旦有了"改角色"，kid 就有了一条升成 owner 的路径。
     */
    @PostMapping("/{familyId}/transfer")
    public ApiResponse<Void> transfer(@RequestAttribute("currentUserId") long userId,
                                      @PathVariable long familyId,
                                      @RequestBody TransferRequest request) {
        deletionService.transferOwnership(userId, familyId, request.targetMemberId());
        return ApiResponse.ok();
    }

    /**
     * 当前家庭的删除状态（任何成员都能看）。
     *
     * <p>冷静期横幅要显示倒计时，而「我的家庭」列表只带 {@code status} 不带两个时刻。
     * 让前端自己算"还剩几天"，就得把 {@code purge_available_at} 也塞进列表响应——
     * 那是给 99% 不关心删除的家庭白加两个字段。
     */
    @GetMapping("/{familyId}/deletion")
    public ApiResponse<FamilyDeletionView> deletionState(@RequestAttribute("currentUserId") long userId,
                                                         @PathVariable long familyId) {
        return ApiResponse.ok(deletionService.deletionState(userId, familyId));
    }

    /**
     * 申请删除家庭：{@code active → frozen}，进入冷静期。
     *
     * <p>返回整包状态（含剩余秒数与两个 can* 派生位）：前端直接拿它渲染横幅与按钮，
     * 不用自己算"到底能不能撤销/确认"。
     */
    @PostMapping("/{familyId}/delete-request")
    public ApiResponse<FamilyDeletionView> requestDelete(@RequestAttribute("currentUserId") long userId,
                                                         @PathVariable long familyId,
                                                         @RequestBody(required = false) DeleteRequestBody request) {
        return ApiResponse.ok(deletionService.requestDelete(userId, familyId,
                request == null ? null : request.confirmName()));
    }

    /** 撤销删除：{@code frozen → active}。还没二次确认前任何时候都能撤销，满了冷静期也能。 */
    @PostMapping("/{familyId}/delete-cancel")
    public ApiResponse<FamilyDeletionView> cancelDelete(@RequestAttribute("currentUserId") long userId,
                                                        @PathVariable long familyId) {
        return ApiResponse.ok(deletionService.cancelDelete(userId, familyId));
    }

    /**
     * 二次确认删除：{@code frozen → purging}，同步部分只移成员，数据由后台分批清。
     *
     * <p>冷静期未满返回 {@code 403/3013}，message 里带剩余秒数——前端显示倒计时即可。
     */
    @PostMapping("/{familyId}/delete-confirm")
    public ApiResponse<FamilyDeletionView> confirmDelete(@RequestAttribute("currentUserId") long userId,
                                                         @PathVariable long familyId) {
        return ApiResponse.ok(deletionService.confirmDelete(userId, familyId));
    }
}
