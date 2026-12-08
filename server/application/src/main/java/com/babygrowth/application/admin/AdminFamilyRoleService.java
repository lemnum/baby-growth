package com.babygrowth.application.admin;

import com.babygrowth.application.error.BizException;
import com.babygrowth.application.family.FamilyService;
import com.babygrowth.application.model.Views.RolePermissionMatrix;
import com.babygrowth.application.model.Views.RolePermissionView;
import com.babygrowth.application.model.Views.RoleView;
import com.babygrowth.application.port.AuthStore;
import com.babygrowth.application.port.RoleTemplateStore;
import java.time.Clock;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 家庭角色默认模板（系统管理员）。
 *
 * <p><b>管的是"此后新建的家庭长什么样"，不是"现在这些家庭"</b>。实例层（{@code family_role*}）
 * 在建家庭时整份拷贝，读取时从不回落模板，所以这里改完不会追溯任何既有家庭。
 * 这不是实现偷懒——反过来做的话，管理员调一下"亲友能不能发日记"，几千个家庭里那些
 * 创建者从没动过的格子会同时变，而他们完全不知道发生过这件事。
 *
 * <p>与家庭内配置（{@code MemberService#updateRolePermissions}）是两条独立的入口，
 * 校验也不同：那边只认本家庭 {@code family_role} 里有的角色，这边只认模板表里有的角色。
 * 混成一个"谁调用就改哪层"的方法，迟早会出现"管理员以为在改默认值，实际改了一个家庭"。
 */
@Service
public class AdminFamilyRoleService {

    private static final Logger log = LoggerFactory.getLogger(AdminFamilyRoleService.class);

    private static final String ROLE_ADMIN = "ROLE_ADMIN";

    private final RoleTemplateStore templates;
    private final AuthStore auth;
    private final AdminAuditService audit;
    private final Clock clock;

    public AdminFamilyRoleService(RoleTemplateStore templates, AuthStore auth,
                                  AdminAuditService audit, Clock clock) {
        this.templates = templates;
        this.auth = auth;
        this.audit = audit;
        this.clock = clock;
    }

    /** 默认模板整包：角色 Tab + 全部格子。 */
    public RolePermissionMatrix defaults(long operatorId) {
        requireAdmin(operatorId);
        return matrix();
    }

    /**
     * 整包更新默认模板。
     *
     * <p>整包而不是逐格：管理端一屏就是全部格子，逐格提交只会多 N 次往返和 N 种失败组合。
     *
     * <p>值没变就不写库、不记审计——重复保存不该在审计里留下两条一样的记录，
     * 这条规则和 {@link AdminConfigService#write} 保持一致。
     *
     * <p>传入未在模板里的角色或不在 {@link FamilyService#SWITCHABLE_PERMS} 里的权限项，
     * 直接 {@code 400} 而不是静默跳过：静默跳过会让管理端显示一个"改了但没生效"的勾。
     */
    @Transactional
    public RolePermissionMatrix updateDefaults(long operatorId, List<RolePermissionView> updates) {
        requireAdmin(operatorId);
        if (updates == null || updates.isEmpty()) {
            throw BizException.badRequest(1020, "请至少提交一项权限");
        }

        List<RolePermissionView> current = templates.listPermissions();
        Set<String> knownRoles = new HashSet<>();
        for (RoleView role : templates.listRoles()) {
            knownRoles.add(role.roleCode());
        }

        long now = clock.millis();
        for (RolePermissionView update : updates) {
            if (update.roleCode() == null || !knownRoles.contains(update.roleCode())) {
                throw BizException.badRequest(1020, "未知角色：" + update.roleCode());
            }
            if (!FamilyService.SWITCHABLE_PERMS.contains(update.permCode())) {
                throw BizException.badRequest(1020, "未知权限项：" + update.permCode());
            }
            Boolean before = find(current, update.roleCode(), update.permCode());
            if (before == null) {
                throw BizException.badRequest(1020,
                        "默认模板里没有这一格：" + update.roleCode() + " × " + update.permCode());
            }
            if (before == update.allow()) {
                continue;
            }
            templates.updatePermission(update.roleCode(), update.permCode(),
                    update.allow(), operatorId, now);
            audit.record(operatorId, AdminAuditService.TARGET_ROLE_TEMPLATE, null, "role_template.write",
                    "{\"role\":\"" + update.roleCode() + "\",\"perm\":\"" + update.permCode()
                            + "\",\"allow\":" + before + "}",
                    "{\"role\":\"" + update.roleCode() + "\",\"perm\":\"" + update.permCode()
                            + "\",\"allow\":" + update.allow() + "}");
            log.info("管理员改家庭角色默认 operator={} role={} perm={} {} -> {}",
                    operatorId, update.roleCode(), update.permCode(), before, update.allow());
        }
        return matrix();
    }

    // ------------------------------------------------------------------ 内部

    private RolePermissionMatrix matrix() {
        return new RolePermissionMatrix(templates.listRoles(), templates.listPermissions());
    }

    private static Boolean find(List<RolePermissionView> rows, String roleCode, String permCode) {
        for (RolePermissionView row : rows) {
            if (row.roleCode().equals(roleCode) && row.permCode().equals(permCode)) {
                return row.allow();
            }
        }
        return null;
    }

    private void requireAdmin(long userId) {
        if (!auth.hasRole(userId, ROLE_ADMIN)) {
            throw BizException.forbidden(3007, "只有管理员可以改家庭角色默认值");
        }
    }
}
