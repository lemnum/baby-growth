package io.github.lemnum.growth.infrastructure.persistence.store;

import io.github.lemnum.growth.application.model.Views.ChildBrief;
import io.github.lemnum.growth.application.model.Views.ChildRelationItem;
import io.github.lemnum.growth.application.model.Views.ChildView;
import io.github.lemnum.growth.application.model.Views.FamilyCapacity;
import io.github.lemnum.growth.application.model.Views.FamilyCapabilities;
import io.github.lemnum.growth.application.model.Views.FamilyProfile;
import io.github.lemnum.growth.application.model.Views.FamilyRolePermissionRow;
import io.github.lemnum.growth.application.model.Views.MemberRelation;
import io.github.lemnum.growth.application.model.Views.MemberRow;
import io.github.lemnum.growth.application.model.Views.MemberView;
import io.github.lemnum.growth.application.model.Views.MyFamilyView;
import io.github.lemnum.growth.application.model.Views.RolePermissionView;
import io.github.lemnum.growth.application.model.Views.RoleView;
import io.github.lemnum.growth.application.port.FamilyStore;
import io.github.lemnum.growth.application.port.FamilyStore.ChildPurgeCandidate;
import io.github.lemnum.growth.infrastructure.persistence.entity.Child;
import io.github.lemnum.growth.infrastructure.persistence.entity.Family;
import io.github.lemnum.growth.infrastructure.persistence.entity.FamilyMember;
import io.github.lemnum.growth.infrastructure.persistence.mapper.ChildMapper;
import io.github.lemnum.growth.infrastructure.persistence.mapper.ChildVaccinationMapper;
import io.github.lemnum.growth.infrastructure.persistence.mapper.DiaryChildMapper;
import io.github.lemnum.growth.infrastructure.persistence.mapper.DiaryMapper;
import io.github.lemnum.growth.infrastructure.persistence.mapper.FamilyMapper;
import io.github.lemnum.growth.infrastructure.persistence.mapper.FamilyMemberMapper;
import io.github.lemnum.growth.infrastructure.persistence.mapper.FamilyRoleMapper;
import io.github.lemnum.growth.infrastructure.persistence.mapper.GrowthRecordMapper;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** {@link FamilyStore} 的 MyBatis 实现。 */
@Component
public class FamilyStoreImpl implements FamilyStore {

    private final FamilyMapper familyMapper;
    private final FamilyMemberMapper memberMapper;
    private final FamilyRoleMapper roleMapper;
    private final ChildMapper childMapper;
    /** 只用于删宝宝时的级联，不参与家庭与成员的任何常规读写。 */
    private final ChildVaccinationMapper vaccinationMapper;
    /** 同上：只为 {@link #purgePendingChild} 存在。 */
    private final GrowthRecordMapper growthMapper;
    /** 删宝宝时解除 diary_child 关联并改派日记主归属（V26 多宝宝日报）。 */
    private final DiaryChildMapper diaryChildMapper;
    private final DiaryMapper diaryMapper;

    public FamilyStoreImpl(FamilyMapper familyMapper,
                           FamilyMemberMapper memberMapper,
                           FamilyRoleMapper roleMapper,
                           ChildMapper childMapper,
                           ChildVaccinationMapper vaccinationMapper,
                           GrowthRecordMapper growthMapper,
                           DiaryChildMapper diaryChildMapper,
                           DiaryMapper diaryMapper) {
        this.familyMapper = familyMapper;
        this.memberMapper = memberMapper;
        this.roleMapper = roleMapper;
        this.childMapper = childMapper;
        this.vaccinationMapper = vaccinationMapper;
        this.growthMapper = growthMapper;
        this.diaryChildMapper = diaryChildMapper;
        this.diaryMapper = diaryMapper;
    }

    @Override
    public long createFamily(String name, int maxMembers, long now) {
        Family family = Family.create(name, maxMembers, now);
        familyMapper.insert(family);
        return family.getId();
    }

    @Override
    public void setOwnerMember(long familyId, long memberId) {
        familyMapper.updateOwnerMember(familyId, memberId);
    }

    @Override
    public Optional<FamilyProfile> findProfile(long familyId) {
        return Optional.ofNullable(familyMapper.findProfile(familyId));
    }

    @Override
    public boolean updateProfile(long familyId, String name, Long coverFileId,
                                 long now, long dayStart) {
        return familyMapper.updateProfile(familyId, name, coverFileId, now, dayStart) == 1;
    }

    @Override
    public Long findNameChangedAt(long familyId) {
        return familyMapper.findNameChangedAt(familyId);
    }

    @Override
    public boolean isCoverCandidate(long familyId, long coverFileId) {
        return familyMapper.countCoverCandidate(familyId, coverFileId) > 0;
    }

    @Override
    public long addMember(long familyId, long userId, String role, String remark, long now) {
        FamilyMember member = FamilyMember.of(familyId, userId, role, remark, now);
        memberMapper.insert(member);
        return member.getId();
    }

    @Override
    public Optional<MemberView> findActiveMember(long familyId, long userId) {
        return Optional.ofNullable(memberMapper.findMemberWithFamily(familyId, userId));
    }

    @Override
    public List<MyFamilyView> listMyFamilies(long userId) {
        return memberMapper.findMyFamilies(userId);
    }

    @Override
    public List<ChildBrief> listChildrenOfFamilies(List<Long> familyIds) {
        if (familyIds == null || familyIds.isEmpty()) {
            // 没有家庭就不查：MyBatis 会把空集合展开成 IN ()，SQLite 直接报语法错误
            return List.of();
        }
        return childMapper.findBriefsByFamilies(familyIds);
    }

    @Override
    public int countOwnedFamiliesOfUser(long userId) {
        return memberMapper.countOwnedByUser(userId);
    }

    @Override
    public Optional<Boolean> findRolePermission(long familyId, String roleCode, String permCode) {
        return Optional.ofNullable(roleMapper.findRolePermission(familyId, roleCode, permCode));
    }

    @Override
    public Optional<Boolean> findTemplatePermission(String roleCode, String permCode) {
        return Optional.ofNullable(roleMapper.findTemplatePermission(roleCode, permCode));
    }

    @Override
    public List<FamilyRolePermissionRow> findRolePermissionsOfFamilies(List<Long> familyIds) {
        if (familyIds == null || familyIds.isEmpty()) {
            return List.of();
        }
        return roleMapper.findRolePermissionsOfFamilies(familyIds);
    }

    @Override
    public List<RolePermissionView> listTemplatePermissions() {
        return roleMapper.findTemplatePermissions();
    }

    @Override
    public int copyRoleTemplates(long familyId, long now, long operatorId) {
        roleMapper.copyRolesFromTemplate(familyId, now, operatorId);
        return roleMapper.copyPermissionsFromTemplate(familyId, now, operatorId);
    }

    @Override
    public long addChild(long familyId, String name, String gender, String birthday,
                         int birthOrder, int sortOrder, long createdBy, long now) {
        Child child = Child.of(familyId, name, gender, birthday, birthOrder, sortOrder, createdBy, now);
        childMapper.insert(child);
        return child.getId();
    }

    @Override
    public Optional<ChildView> findChild(long childId) {
        return Optional.ofNullable(childMapper.findChild(childId));
    }

    @Override
    public Optional<ChildBrief> findChildBrief(long childId) {
        return Optional.ofNullable(childMapper.findBrief(childId));
    }

    @Override
    public int countChildren(long familyId) {
        return childMapper.countByFamily(familyId);
    }

    // ---------------------------------------------------------------- 成员管理

    @Override
    public List<MemberRow> listMembers(long familyId) {
        return memberMapper.findMembers(familyId);
    }

    @Override
    public int updateMemberRole(long familyId, long memberId, String roleCode) {
        return memberMapper.updateMemberRole(familyId, memberId, roleCode);
    }

    @Override
    public int updateMemberRemark(long familyId, long memberId, String remark) {
        return memberMapper.updateMemberRemark(familyId, memberId, remark);
    }

    @Override
    public List<MemberRelation> listRelations(List<Long> memberIds) {
        if (memberIds == null || memberIds.isEmpty()) {
            // 空集合会被展开成 IN ()，SQLite 直接语法错误（同 listChildrenOfFamilies）
            return List.of();
        }
        return memberMapper.findRelations(memberIds);
    }

    @Override
    public Optional<FamilyCapacity> findCapacity(long familyId) {
        return Optional.ofNullable(familyMapper.findCapacity(familyId));
    }

    @Override
    public boolean markMemberLeft(long familyId, long memberId, String status,
                                  String exitReason, long now) {
        return memberMapper.markLeft(familyId, memberId, status, exitReason, now) == 1;
    }

    @Override
    public void recountMembers(long familyId, long now) {
        // 传 now 进来而不是在实现里取 System.currentTimeMillis：时钟必须由用例层注入，
        // 否则测试里改不动时间，也没法和同一事务里的其它时间戳对齐
        familyMapper.recountMembers(familyId, now);
    }

    @Override
    public int countActiveMembers(long familyId) {
        return memberMapper.countActive(familyId);
    }

    @Override
    public boolean isChildBound(long childId) {
        return memberMapper.countChildBound(childId) > 0;
    }

    @Override
    public boolean userHasBoundChild(long familyId, long userId) {
        return memberMapper.countUserBoundChild(familyId, userId) > 0;
    }

    @Override
    public boolean bindChildAccount(long familyId, long childId, long userId, long boundBy, long now) {
        return memberMapper.insertBinding(familyId, childId, userId, boundBy, now) == 1;
    }

    @Override
    public void addRelation(long familyId, long memberId, long childId, String relation,
                            long createdBy, long now) {
        memberMapper.insertRelation(familyId, memberId, childId, relation, createdBy, now);
    }

    // ---------------------------------------------------------------- 宝宝档案（编辑 / 删除 / 称谓）

    @Override
    public boolean updateChild(long familyId, long childId, String name, String gender,
                               String birthday, Long avatarFileId, Long backgroundFileId,
                               double avatarFocusX, double avatarFocusY, double avatarZoom,
                               double backgroundFocusX, double backgroundFocusY, double backgroundZoom, long now) {
        return childMapper.updateChild(familyId, childId, name, gender, birthday,
                avatarFileId, backgroundFileId,
                avatarFocusX, avatarFocusY, avatarZoom,
                backgroundFocusX, backgroundFocusY, backgroundZoom, now) == 1;
    }

    @Override
    @Transactional
    public boolean reorderChildren(long familyId, List<Long> childIds, long now) {
        List<Long> current = childMapper.findActiveIds(familyId);
        if (current.size() != childIds.size()
                || !new HashSet<>(current).equals(new HashSet<>(childIds))) {
            return false;
        }
        for (int i = 0; i < childIds.size(); i++) {
            // 集合一致时能走到这里；逐条 CAS 挡的是"校验后、写入前"刚好有人删了档案
            if (childMapper.updateSortOrder(familyId, childIds.get(i), i + 1, now) != 1) {
                return false;
            }
        }
        return true;
    }

    @Override
    public boolean requestChildDelete(long familyId, long childId, long requestedBy,
                                      long now, long purgeAt) {
        return childMapper.markPendingDelete(familyId, childId, requestedBy, now, purgeAt) == 1;
    }

    @Override
    public boolean cancelChildDelete(long familyId, long childId, long now) {
        return childMapper.clearPendingDelete(familyId, childId, now) == 1;
    }

    @Override
    public Optional<Long> findChildPendingPurgeAt(long childId) {
        return Optional.ofNullable(childMapper.findPendingPurgeAt(childId));
    }

    @Override
    public boolean hasPendingChild(long familyId) {
        return childMapper.countPending(familyId) > 0;
    }

    @Override
    public List<ChildPurgeCandidate> findChildDeleteDue(long now, int limit) {
        return childMapper.findDueForPurge(now, limit);
    }

    @Override
    @Transactional
    public boolean purgePendingChild(long familyId, long childId, long deletedBy, long now) {
        // 顺序：先删档案本体，再清挂在他名下的东西。反过来的话，档案删除失败会留下
        // "绑定没了、档案还在"的中间态，比"档案没了、绑定还在"更难修（后者只要再删一次档案）。
        if (childMapper.purgePending(familyId, childId, deletedBy, now) != 1) {
            return false;
        }
        // 多宝宝日记（V26）：先处理 diary_child 再清其他级联。
        // 1) 主归属（is_primary=1 / diary.child_id）指向这个宝宝的日记，改派给剩余关联里
        //    未删除、非待删除、排序最靠前的宝宝；2) 再解除这个宝宝在所有日记上的关联。
        // 顺序不能反：先解除会导致查不到"当前主归属是谁"，也无法挑出剩余候选。
        for (Long diaryId : diaryChildMapper.findDiaryIdsLinkedToChild(familyId, childId)) {
            Long replacement = diaryChildMapper.findReplacementChild(diaryId, childId);
            if (replacement != null) {
                diaryChildMapper.markPrimary(diaryId, replacement);
                diaryMapper.updatePrimaryChild(familyId, diaryId, replacement, now);
            }
        }
        diaryChildMapper.softDeleteByChild(familyId, childId);
        memberMapper.softDeleteBindingsOfChild(childId, now);
        memberMapper.softDeleteRelationsOfChild(childId, now);
        // 孩子名下的内容表：不清就是"查不到、也删不掉"的孤儿行——查询一律先 requireChild，
        // 档案一删这些行就再也没有入口，只有删家庭那条遍历才碰得到（而家庭可能一直不删）
        vaccinationMapper.softDeleteByChild(childId, deletedBy, now);
        growthMapper.softDeleteByChild(childId, deletedBy, now);
        return true;
    }

    @Override
    public int countActiveDiariesOfChild(long childId) {
        return childMapper.countActiveDiaries(childId);
    }

    @Override
    public int countSoleActiveDiariesOfChild(long childId) {
        return childMapper.countSoleActiveDiaries(childId);
    }

    @Override
    public Optional<Long> findBoundUserId(long childId) {
        return Optional.ofNullable(memberMapper.findBoundUserId(childId));
    }

    @Override
    public boolean unbindChildAccount(long familyId, long childId, long operatorId, long now) {
        Long boundUserId = memberMapper.findBoundUserId(childId);
        if (boundUserId == null) {
            return false;
        }
        // 先绑定：这一步失败就整体不动，不会留下"人走了、绑定还在"的死局
        if (memberMapper.softDeleteBinding(familyId, childId, boundUserId, now) != 1) {
            return false;
        }
        memberMapper.softDeleteRelationsOfChild(childId, now);
        Long memberId = memberMapper.findActiveMemberId(familyId, boundUserId);
        if (memberId != null) {
            // exit_reason 用 unbind 而不是 kicked：日志与排查时"他自己走"和"被解绑"必须分得开
            memberMapper.markLeft(familyId, memberId, "removed", "unbind", now);
            familyMapper.recountMembers(familyId, now);
        }
        return true;
    }

    @Override
    public List<ChildRelationItem> listRelationsOfChild(long familyId, long childId) {
        return memberMapper.findRelationsOfChild(familyId, childId);
    }

    @Override
    public void upsertRelation(long familyId, long memberId, long childId, String relation,
                               long createdBy, long now) {
        if (memberMapper.updateRelation(memberId, childId, relation, now) == 0) {
            memberMapper.insertRelation(familyId, memberId, childId, relation, createdBy, now);
        }
    }

    // ---------------------------------------------------------------- 开关

    @Override
    public List<RoleView> listRoles(long familyId) {
        return roleMapper.findRoles(familyId);
    }

    @Override
    public List<RolePermissionView> listRolePermissions(long familyId) {
        return roleMapper.findRolePermissions(familyId);
    }

    @Override
    public boolean updateRolePermission(long familyId, String roleCode, String permCode, boolean allow,
                                        long updatedBy, long now) {
        return roleMapper.updateRolePermission(familyId, roleCode, permCode, allow, updatedBy, now) == 1;
    }

    // ---------------------------------------------------------------- 转让创建者

    @Override
    public boolean transferOwner(long familyId, long fromMemberId, long toMemberId, long now) {
        // 只改一个字段。原来要「先降后升」两步，是因为 role 上的部分唯一索引不许中途有两个 owner；
        // owner 移出 role 后没有这个约束，一步到位，「降了但没升上」的中间态从结构上消失。
        return memberMapper.transferOwnerTo(familyId, fromMemberId, toMemberId, now) == 1;
    }
}
