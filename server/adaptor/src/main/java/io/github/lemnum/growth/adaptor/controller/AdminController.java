package io.github.lemnum.growth.adaptor.controller;

import io.github.lemnum.growth.adaptor.web.ApiResponse;
import io.github.lemnum.growth.application.admin.AdminAuditService;
import io.github.lemnum.growth.application.admin.AdminConfigService;
import io.github.lemnum.growth.application.admin.AdminFamilyRoleService;
import io.github.lemnum.growth.application.admin.AdminUserService;
import io.github.lemnum.growth.application.model.Views.AdminAuditPage;
import io.github.lemnum.growth.application.model.Views.AdminConfigItem;
import io.github.lemnum.growth.application.model.Views.AdminOverviewView;
import io.github.lemnum.growth.application.model.Views.AdminUserDetailView;
import io.github.lemnum.growth.application.model.Views.AdminUserPage;
import io.github.lemnum.growth.application.model.Views.RolePermissionMatrix;
import io.github.lemnum.growth.application.model.Views.RolePermissionView;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理员专区（小程序内）的后端入口。
 *
 * <p>统一挂在 {@code /api/admin} 下，权限由每个用例方法自己校验（{@code ROLE_ADMIN}）。
 * 不在拦截器里按路径前缀拦，是因为"管理端"不是一条路径而是一组能力：
 * 将来若出现"会员也能看的数据"（例如只读的统计），把它放进同一个前缀却要求不同权限时，
 * 路径级拦截要么放开过头，要么得写例外表——那都在正确的方向上越走越远。
 *
 * <p>写接口都是幂等的：状态/角色/配置与当前值一致时返回现状，不报错、不写审计。
 */
@RestController
@RequestMapping("/api/admin")
public class AdminController {

    private final AdminUserService userService;
    private final AdminConfigService configService;
    private final AdminAuditService auditService;
    private final AdminFamilyRoleService familyRoleService;

    public AdminController(AdminUserService userService,
                           AdminConfigService configService,
                           AdminAuditService auditService,
                           AdminFamilyRoleService familyRoleService) {
        this.userService = userService;
        this.configService = configService;
        this.auditService = auditService;
        this.familyRoleService = familyRoleService;
    }

    public record StatusRequest(String status) {
    }

    public record RolesRequest(List<String> roleCodes) {
    }

    public record ConfigRequest(String key, String value) {
    }

    /**
     * 家庭角色默认模板。{@code permissions} 里每一项是"这一格该开还是该关"，
     * 不带的就是"不改"——整包提交但语义是逐格覆盖，前端不必把 21 格全发上来。
     */
    public record RoleDefaultsRequest(List<RolePermissionView> permissions) {
    }

    @GetMapping("/overview")
    public ApiResponse<AdminOverviewView> overview(@RequestAttribute("currentUserId") long operatorId) {
        return ApiResponse.ok(userService.overview(operatorId));
    }

    /**
     * @param keyword  用户名 / 昵称 / 手机号，空则不过滤
     * @param status   {@code active|disabled|pending}，空则全部
     * @param page     从 1 开始
     * @param pageSize 默认 20，上限 50
     */
    @GetMapping("/users")
    public ApiResponse<AdminUserPage> users(@RequestAttribute("currentUserId") long operatorId,
                                            @RequestParam(required = false) String keyword,
                                            @RequestParam(required = false) String status,
                                            @RequestParam(defaultValue = "1") int page,
                                            @RequestParam(defaultValue = "20") int pageSize) {
        return ApiResponse.ok(userService.list(operatorId, keyword, status, page, pageSize));
    }

    @GetMapping("/users/{id}")
    public ApiResponse<AdminUserDetailView> user(@RequestAttribute("currentUserId") long operatorId,
                                                 @PathVariable long id) {
        return ApiResponse.ok(userService.detail(operatorId, id));
    }

    /** 启停账号。body {@code {"status":"disabled"}} / {@code {"status":"active"}}。 */
    @PatchMapping("/users/{id}/status")
    public ApiResponse<AdminUserDetailView> changeStatus(@RequestAttribute("currentUserId") long operatorId,
                                                         @PathVariable long id,
                                                         @RequestBody StatusRequest request) {
        return ApiResponse.ok(userService.changeStatus(operatorId, id, request.status()));
    }

    /** 全量替换角色。body {@code {"roleCodes":["ROLE_NORMAL"]}}，不允许为空。 */
    @PutMapping("/users/{id}/roles")
    public ApiResponse<AdminUserDetailView> setRoles(@RequestAttribute("currentUserId") long operatorId,
                                                     @PathVariable long id,
                                                     @RequestBody RolesRequest request) {
        return ApiResponse.ok(userService.setRoles(operatorId, id, request.roleCodes()));
    }

    @GetMapping("/config")
    public ApiResponse<List<AdminConfigItem>> config(@RequestAttribute("currentUserId") long operatorId) {
        return ApiResponse.ok(configService.list(operatorId));
    }

    /** 改一项。body {@code {"key":"file_retention_days","value":"30"}}。 */
    @PutMapping("/config")
    public ApiResponse<AdminConfigItem> writeConfig(@RequestAttribute("currentUserId") long operatorId,
                                                    @RequestBody ConfigRequest request) {
        return ApiResponse.ok(configService.write(operatorId, request.key(), request.value()));
    }

    /**
     * 家庭角色默认模板：新建家庭时拷的就是这一份。
     *
     * <p>改这里<b>不影响已存在的家庭</b>——实例层是整份快照，读取时不回落模板。
     * 所以这个页面上的每一个勾都只对"此后新建的家庭"生效，前端必须在页面上说明这一点，
     * 否则管理员会以为自己在给老家庭打补丁。
     */
    @GetMapping("/family-role-defaults")
    public ApiResponse<RolePermissionMatrix> roleDefaults(@RequestAttribute("currentUserId") long operatorId) {
        return ApiResponse.ok(familyRoleService.defaults(operatorId));
    }

    /** 改默认模板。body {@code {"permissions":[{"roleCode":"kid","permCode":"growth.edit","allow":true}]}}。 */
    @PutMapping("/family-role-defaults")
    public ApiResponse<RolePermissionMatrix> writeRoleDefaults(
            @RequestAttribute("currentUserId") long operatorId,
            @RequestBody RoleDefaultsRequest request) {
        return ApiResponse.ok(familyRoleService.updateDefaults(operatorId, request.permissions()));
    }

    @GetMapping("/audit-logs")
    public ApiResponse<AdminAuditPage> auditLogs(@RequestAttribute("currentUserId") long operatorId,
                                                 @RequestParam(defaultValue = "1") int page,
                                                 @RequestParam(defaultValue = "20") int pageSize) {
        return ApiResponse.ok(auditService.page(operatorId, page, pageSize));
    }
}
