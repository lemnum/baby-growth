package io.github.lemnum.growth.infrastructure.persistence.repository;

import io.github.lemnum.growth.application.model.Views.FamilyLifecycle;
import io.github.lemnum.growth.application.model.Views.MemberRow;
import io.github.lemnum.growth.application.port.FamilyDeletionStore;
import io.github.lemnum.growth.application.port.FamilyStore;
import io.github.lemnum.growth.common.domain.family.ChangeFamilyMemberRemark;
import io.github.lemnum.growth.common.domain.family.ChangeFamilyMemberRole;
import io.github.lemnum.growth.common.domain.family.ClaimFamilyForPurge;
import io.github.lemnum.growth.common.domain.family.EjectFamilyMembers;
import io.github.lemnum.growth.common.domain.family.Family;
import io.github.lemnum.growth.common.domain.family.FamilyMember;
import io.github.lemnum.growth.common.domain.family.FamilyMutation;
import io.github.lemnum.growth.common.domain.family.FamilyRepository;
import io.github.lemnum.growth.common.domain.family.FreezeFamily;
import io.github.lemnum.growth.common.domain.family.MarkFamilyMemberLeft;
import io.github.lemnum.growth.common.domain.family.RevokeFamilyInvites;
import io.github.lemnum.growth.common.domain.family.TransferFamilyOwner;
import io.github.lemnum.growth.common.domain.family.UnfreezeFamily;
import io.github.lemnum.growth.common.domain.family.UpdateFamilyProfile;
import io.github.lemnum.growth.common.domain.family.ZeroFamilyMembers;
import io.github.lemnum.growth.common.domain.shared.DomainException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Repository;

/**
 * 家庭聚合的仓储实现：行 ↔ 聚合的重建与写指令翻译。
 *
 * <p>底层复用 {@link FamilyStore} 与 {@link FamilyDeletionStore} 的既有 SQL（保留全部 CAS 与
 * 唯一约束语义），不改表、不改错误码；聚合只产出"做什么"，这里负责"用哪条带条件的 UPDATE 做"。
 * 任一 CAS 影响 0 行即抛领域异常回滚整批，并把两种删除确认失败（未到期 3013 / 状态已变 5009）
 * 按既有口径区分。
 */
@Repository
public class FamilyRepositoryImpl implements FamilyRepository {

    private final FamilyStore families;
    private final FamilyDeletionStore deletions;

    public FamilyRepositoryImpl(FamilyStore families, FamilyDeletionStore deletions) {
        this.families = families;
        this.deletions = deletions;
    }

    @Override
    public long create(String name, long ownerUserId, int maxMembers, long now) {
        long familyId = families.createFamily(name, maxMembers, now);
        // 成员行的 role 是 parent 而不是 owner：创建者身份记在 owner_member_id 上，role 只表达权限档位
        long memberId = families.addMember(familyId, ownerUserId, "parent", null, now);
        families.setOwnerMember(familyId, memberId);
        // 角色与权限整份从模板拷贝（3 + 21 行）；拷 0 行说明模板数据缺失，整体失败
        int copied = families.copyRoleTemplates(familyId, now, ownerUserId);
        if (copied == 0) {
            throw DomainException.internal(9001, "家庭角色模板缺失，请联系管理员");
        }
        return familyId;
    }

    @Override
    public Family find(long familyId) {
        Optional<FamilyLifecycle> lifecycle = deletions.findLifecycle(familyId);
        if (lifecycle.isEmpty()) {
            return null;
        }
        FamilyLifecycle lc = lifecycle.get();
        List<FamilyMember> members = new ArrayList<>();
        for (MemberRow row : families.listMembers(familyId)) {
            members.add(new FamilyMember(row.memberId(), row.userId(), row.role(), row.isOwner(),
                    row.remark(), row.joinedAt()));
        }
        return Family.reconstruct(lc.familyId(), lc.name(), lc.ownerMemberId(), lc.status(),
                lc.freezeAt(), lc.purgeAvailableAt(), members);
    }

    @Override
    public void save(Family family) {
        for (FamilyMutation m : family.drainMutations()) {
            if (m instanceof UpdateFamilyProfile u) {
                if (!families.updateProfile(family.id(), u.getName(), u.getCoverFileId(),
                        u.getNow(), u.getDayStart())) {
                    // 两个 CAS 都失败成 0 行：先分清是家庭没了，还是今天已经改过名
                    if (families.findNameChangedAt(family.id()) == null) {
                        throw DomainException.conflict(5009, "家庭状态已变更，请刷新后重试");
                    }
                    throw DomainException.forbidden(3019, "家庭名称每天只能修改一次，明天再来");
                }
            } else if (m instanceof TransferFamilyOwner t) {
                if (!families.transferOwner(family.id(), t.getFromMemberId(), t.getToMemberId(),
                        t.getNow())) {
                    throw DomainException.conflict(5009, "家庭状态已变更，请刷新后重试");
                }
            } else if (m instanceof FreezeFamily f) {
                if (!deletions.freeze(family.id(), f.getNow(), f.getAvailableAt(), f.getBy())) {
                    throw DomainException.conflict(5009, "家庭状态已变更，请刷新后重试");
                }
            } else if (m instanceof UnfreezeFamily u) {
                if (!deletions.unfreeze(family.id(), u.getNow())) {
                    throw DomainException.conflict(5009, "家庭状态已变更，请刷新后重试");
                }
            } else if (m instanceof ClaimFamilyForPurge c) {
                if (!deletions.claimForPurge(family.id(), c.getNow())) {
                    // 影响 0 行：再读一次状态区分「未到期 3013 + 剩余秒」与「状态已变 5009」
                    long now = c.getNow();
                    Long availableAt = deletions.findLifecycle(family.id())
                            .map(FamilyLifecycle::purgeAvailableAt)
                            .orElse(null);
                    long at = availableAt == null ? now : availableAt;
                    int remaining = (int) Math.max(0, (at - now + 999) / 1000);
                    if (remaining > 0) {
                        throw DomainException.forbidden(3013,
                                "冷静期还剩 " + remaining + " 秒，暂时无法删除");
                    }
                    throw DomainException.conflict(5009, "家庭状态已变更，请刷新后重试");
                }
            } else if (m instanceof EjectFamilyMembers e) {
                // 同步部分到此为止：「所有人都看不到」的确切时刻就是下面这一句
                deletions.ejectMembers(family.id(), e.getNow());
            } else if (m instanceof ZeroFamilyMembers z) {
                deletions.zeroMembers(family.id(), z.getNow());
            } else if (m instanceof RevokeFamilyInvites) {
                deletions.revokePendingInvites(family.id());
            } else if (m instanceof MarkFamilyMemberLeft l) {
                if (!families.markMemberLeft(family.id(), l.getMemberId(), l.getStatus(),
                        l.getExitReason(), l.getNow())) {
                    throw DomainException.conflict(5006, l.getConflictMessage());
                }
                families.recountMembers(family.id(), l.getNow());
            } else if (m instanceof ChangeFamilyMemberRole r) {
                if (families.updateMemberRole(family.id(), r.getMemberId(), r.getRoleCode()) != 1) {
                    throw DomainException.conflict(5006, "该成员已不在这个家庭里");
                }
            } else if (m instanceof ChangeFamilyMemberRemark r) {
                if (families.updateMemberRemark(family.id(), r.getMemberId(), r.getRemark()) != 1) {
                    throw DomainException.notFound(4008, "成员不存在或已离开该家庭");
                }
            } else {
                throw new IllegalStateException("未支持的家庭聚合写指令：" + m);
            }
        }
    }

    @Override
    public boolean isEmptyFamily(long familyId) {
        return deletions.isEmptyFamily(familyId);
    }
}
