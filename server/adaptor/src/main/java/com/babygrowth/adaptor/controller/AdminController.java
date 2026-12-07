package com.babygrowth.adaptor.controller;

import com.babygrowth.adaptor.web.ApiResponse;
import com.babygrowth.application.admin.AdminAuditService;
import com.babygrowth.application.admin.AdminConfigService;
import com.babygrowth.application.admin.AdminUserService;
import com.babygrowth.application.model.Views.AdminAuditPage;
import com.babygrowth.application.model.Views.AdminConfigItem;
import com.babygrowth.application.model.Views.AdminOverviewView;
import com.babygrowth.application.model.Views.AdminUserDetailView;
import com.babygrowth.application.model.Views.AdminUserPage;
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

    public AdminController(AdminUserService userService,
                           AdminConfigService configService,
                           AdminAuditService auditService) {
        this.userService = userService;
        this.configService = configService;
        this.auditService = auditService;
    }

    public record StatusRequest(String status) {
    }

    public record RolesRequest(List<String> roleCodes) {
    }

    public record ConfigRequest(String key, String value) {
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

    @GetMapping("/audit-logs")
    public ApiResponse<AdminAuditPage> auditLogs(@RequestAttribute("currentUserId") long operatorId,
                                                 @RequestParam(defaultValue = "1") int page,
                                                 @RequestParam(defaultValue = "20") int pageSize) {
        return ApiResponse.ok(auditService.page(operatorId, page, pageSize));
    }
}
