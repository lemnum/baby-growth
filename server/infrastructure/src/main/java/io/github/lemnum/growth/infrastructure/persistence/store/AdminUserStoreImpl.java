package io.github.lemnum.growth.infrastructure.persistence.store;

import io.github.lemnum.growth.application.model.Views.AdminOverviewView;
import io.github.lemnum.growth.application.model.Views.AdminUserDetailView;
import io.github.lemnum.growth.application.model.Views.AdminUserFamily;
import io.github.lemnum.growth.application.model.Views.AdminUserRow;
import io.github.lemnum.growth.application.port.AdminUserStore;
import io.github.lemnum.growth.infrastructure.persistence.entity.AdminUserDetailData;
import io.github.lemnum.growth.infrastructure.persistence.mapper.AdminUserMapper;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * {@link AdminUserStore} 的实现。
 *
 * <p>详情由两次额外查询拼出来（角色、家庭），不是 N+1——详情本来就只有一页。
 * 列表则是单条 SQL 带齐派生列，因为它要一次显示 20 行。
 */
@Component
public class AdminUserStoreImpl implements AdminUserStore {

    private final AdminUserMapper mapper;

    public AdminUserStoreImpl(AdminUserMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public AdminOverviewView overview(long sinceToday) {
        return mapper.overview(sinceToday);
    }

    @Override
    public List<AdminUserRow> list(String keyword, String status, int offset, int limit, long viewerId) {
        return mapper.list(keyword, status, offset, limit, viewerId);
    }

    @Override
    public long count(String keyword, String status) {
        return mapper.count(keyword, status);
    }

    @Override
    public Optional<AdminUserDetailView> find(long userId, long viewerId) {
        AdminUserDetailData data = mapper.find(userId, viewerId);
        if (data == null) {
            return Optional.empty();
        }
        return Optional.of(new AdminUserDetailView(
                data.id(), data.username(), data.nickname(), data.status(),
                data.registerSource(), data.registeredAt(), data.activatedAt(),
                data.lastLoginAt(), data.phone(), data.hasPassword(), data.wechatBound(),
                data.isAdmin(), data.lastAdmin(), data.self(),
                mapper.findRoleCodes(userId), mapper.findFamilies(userId)));
    }

    @Override
    public Optional<String> findStatus(long userId) {
        return Optional.ofNullable(mapper.findStatus(userId));
    }

    @Override
    public String findUsername(long userId) {
        return mapper.findUsername(userId);
    }

    @Override
    public boolean updateStatus(long userId, String status, long now) {
        return mapper.updateStatus(userId, status, now) > 0;
    }

    @Override
    public List<String> findRoleCodes(long userId) {
        return mapper.findRoleCodes(userId);
    }

    @Override
    public void replaceRoles(long userId, List<Long> roleIds, long operatorId, long now) {
        mapper.clearRoles(userId, now);
        for (Long roleId : roleIds) {
            mapper.insertRole(userId, roleId, operatorId, now);
        }
    }

    @Override
    public Optional<Long> findRoleId(String roleCode) {
        return Optional.ofNullable(mapper.findRoleId(roleCode));
    }

    @Override
    public List<String> allRoleCodes() {
        return mapper.allRoleCodes();
    }

    @Override
    public List<AdminUserFamily> findFamilies(long userId) {
        return mapper.findFamilies(userId);
    }

    @Override
    public long countActiveAdmins() {
        return mapper.countActiveAdmins();
    }

    @Override
    public boolean hasRole(long userId, String roleCode) {
        return mapper.countRole(userId, roleCode) > 0;
    }
}
