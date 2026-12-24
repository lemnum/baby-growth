package io.github.lemnum.growth.infrastructure.persistence.store;

import io.github.lemnum.growth.application.model.Views.InviteView;
import io.github.lemnum.growth.application.port.InviteStore;
import io.github.lemnum.growth.infrastructure.persistence.entity.FamilyInvite;
import io.github.lemnum.growth.infrastructure.persistence.mapper.FamilyInviteMapper;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Component;

/** {@link InviteStore} 的 MyBatis 实现。 */
@Component
public class InviteStoreImpl implements InviteStore {

    private final FamilyInviteMapper mapper;

    public InviteStoreImpl(FamilyInviteMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public long createInvite(long familyId, String inviteeType, String inviteeValue, Long inviteeUserId,
                             String presetRole, Long childId, String remark,
                             long expireAt, long createdBy, long now) {
        FamilyInvite invite = FamilyInvite.of(familyId, inviteeType, inviteeValue, inviteeUserId,
                presetRole, childId, remark, expireAt, createdBy, now);
        mapper.insert(invite);
        return invite.getId();
    }

    @Override
    public Optional<InviteView> findInvite(long inviteId, long now) {
        return Optional.ofNullable(mapper.findInvite(inviteId, now));
    }

    @Override
    public List<InviteView> listPendingOfFamily(long familyId, long now) {
        return mapper.findPendingOfFamily(familyId, now);
    }

    @Override
    public List<InviteView> listRecentOfFamily(long familyId, long since, long now, int limit) {
        return mapper.findRecentOfFamily(familyId, since, now, limit);
    }

    @Override
    public List<InviteView> listPendingForUser(long userId, long now) {
        return mapper.findPendingForUser(userId, now);
    }

    @Override
    public boolean existsPending(long familyId, String inviteeType, String inviteeValue) {
        return mapper.countPending(familyId, inviteeType, inviteeValue) > 0;
    }

    @Override
    public boolean acceptInvite(long inviteId, long memberId, long now) {
        return mapper.accept(inviteId, memberId, now) == 1;
    }

    @Override
    public boolean rejectInvite(long inviteId, long now) {
        return mapper.reject(inviteId, now) == 1;
    }

    @Override
    public boolean revokeInvite(long inviteId, long familyId, long now) {
        return mapper.revoke(inviteId, familyId, now) == 1;
    }
}
