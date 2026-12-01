package com.babygrowth.infrastructure.persistence.store;

import com.babygrowth.application.model.Views.ChildView;
import com.babygrowth.application.model.Views.MemberView;
import com.babygrowth.application.model.Views.SwitchView;
import com.babygrowth.application.port.FamilyStore;
import com.babygrowth.infrastructure.persistence.entity.Child;
import com.babygrowth.infrastructure.persistence.entity.Family;
import com.babygrowth.infrastructure.persistence.entity.FamilyMember;
import com.babygrowth.infrastructure.persistence.entity.FamilyPermissionSwitch;
import com.babygrowth.infrastructure.persistence.mapper.ChildMapper;
import com.babygrowth.infrastructure.persistence.mapper.FamilyMapper;
import com.babygrowth.infrastructure.persistence.mapper.FamilyMemberMapper;
import com.babygrowth.infrastructure.persistence.mapper.FamilyPermissionSwitchMapper;
import java.util.Optional;
import org.springframework.stereotype.Component;

/** {@link FamilyStore} 的 MyBatis 实现。 */
@Component
public class FamilyStoreImpl implements FamilyStore {

    private final FamilyMapper familyMapper;
    private final FamilyMemberMapper memberMapper;
    private final FamilyPermissionSwitchMapper switchMapper;
    private final ChildMapper childMapper;

    public FamilyStoreImpl(FamilyMapper familyMapper,
                           FamilyMemberMapper memberMapper,
                           FamilyPermissionSwitchMapper switchMapper,
                           ChildMapper childMapper) {
        this.familyMapper = familyMapper;
        this.memberMapper = memberMapper;
        this.switchMapper = switchMapper;
        this.childMapper = childMapper;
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
    public long addMember(long familyId, long userId, String role, long now) {
        FamilyMember member = FamilyMember.of(familyId, userId, role, now);
        memberMapper.insert(member);
        return member.getId();
    }

    @Override
    public Optional<MemberView> findActiveMember(long familyId, long userId) {
        return Optional.ofNullable(memberMapper.findMemberWithFamily(familyId, userId));
    }

    @Override
    public int countActiveFamiliesOfUser(long userId) {
        return memberMapper.countActiveByUser(userId);
    }

    @Override
    public Optional<SwitchView> findSwitch(long familyId, String permCode) {
        return Optional.ofNullable(switchMapper.findSwitch(familyId, permCode));
    }

    @Override
    public void addSwitch(long familyId, String permCode, boolean allowParent, boolean allowKid, long now) {
        switchMapper.insert(FamilyPermissionSwitch.of(familyId, permCode, allowParent, allowKid, now));
    }

    @Override
    public long addChild(long familyId, String name, String gender, String birthday,
                         int birthOrder, long createdBy, long now) {
        Child child = Child.of(familyId, name, gender, birthday, birthOrder, createdBy, now);
        childMapper.insert(child);
        return child.getId();
    }

    @Override
    public Optional<ChildView> findChild(long childId) {
        return Optional.ofNullable(childMapper.findChild(childId));
    }

    @Override
    public int countChildren(long familyId) {
        return childMapper.countByFamily(familyId);
    }
}
