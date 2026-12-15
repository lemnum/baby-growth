package io.github.lemnum.growth.infrastructure.persistence.store;

import io.github.lemnum.growth.application.model.Views.RolePermissionView;
import io.github.lemnum.growth.application.model.Views.RoleView;
import io.github.lemnum.growth.application.port.RoleTemplateStore;
import io.github.lemnum.growth.infrastructure.persistence.mapper.FamilyRoleMapper;
import java.util.List;
import org.springframework.stereotype.Component;

/** {@link RoleTemplateStore} 的 MyBatis 实现。 */
@Component
public class RoleTemplateStoreImpl implements RoleTemplateStore {

    private final FamilyRoleMapper mapper;

    public RoleTemplateStoreImpl(FamilyRoleMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public List<RoleView> listRoles() {
        return mapper.findTemplateRoles();
    }

    @Override
    public List<RolePermissionView> listPermissions() {
        return mapper.findTemplatePermissions();
    }

    @Override
    public int updatePermission(String roleCode, String permCode, boolean allow, long operatorId, long now) {
        return mapper.updateTemplatePermission(roleCode, permCode, allow, operatorId, now);
    }
}
