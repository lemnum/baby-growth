package io.github.lemnum.growth.infrastructure.persistence.store;

import io.github.lemnum.growth.application.model.Views.IdentityView;
import io.github.lemnum.growth.application.model.Views.LoginTicket;
import io.github.lemnum.growth.application.model.Views.MeView;
import io.github.lemnum.growth.application.model.Views.PasswordCredential;
import io.github.lemnum.growth.application.model.Views.SmsCodeView;
import io.github.lemnum.growth.application.model.Views.UserView;
import io.github.lemnum.growth.application.port.AuthStore;
import io.github.lemnum.growth.infrastructure.persistence.entity.LoginSession;
import io.github.lemnum.growth.infrastructure.persistence.entity.SmsCode;
import io.github.lemnum.growth.infrastructure.persistence.entity.SmsSendLog;
import io.github.lemnum.growth.infrastructure.persistence.entity.SysUser;
import io.github.lemnum.growth.infrastructure.persistence.entity.SysUserIdentity;
import io.github.lemnum.growth.infrastructure.persistence.entity.SysUserRole;
import io.github.lemnum.growth.infrastructure.persistence.mapper.LoginSessionMapper;
import io.github.lemnum.growth.infrastructure.persistence.mapper.SmsCodeMapper;
import io.github.lemnum.growth.infrastructure.persistence.mapper.SmsSendLogMapper;
import io.github.lemnum.growth.infrastructure.persistence.mapper.SysRoleMapper;
import io.github.lemnum.growth.infrastructure.persistence.mapper.SysUserIdentityMapper;
import io.github.lemnum.growth.infrastructure.persistence.mapper.SysUserMapper;
import io.github.lemnum.growth.infrastructure.persistence.mapper.SysUserRoleMapper;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * {@link AuthStore} 的 MyBatis 实现。
 *
 * <p>这一层只做"实体 ↔ 读模型"的搬运，不含业务判断：判定顺序全部留在用例层，
 * 否则同一条规则会在服务里和仓储里各写一遍，改一处漏一处。
 */
@Component
public class AuthStoreImpl implements AuthStore {

    private final SysUserMapper userMapper;
    private final SysUserIdentityMapper identityMapper;
    private final SysRoleMapper roleMapper;
    private final SysUserRoleMapper userRoleMapper;
    private final LoginSessionMapper sessionMapper;
    private final SmsCodeMapper smsCodeMapper;
    private final SmsSendLogMapper smsLogMapper;

    public AuthStoreImpl(SysUserMapper userMapper,
                         SysUserIdentityMapper identityMapper,
                         SysRoleMapper roleMapper,
                         SysUserRoleMapper userRoleMapper,
                         LoginSessionMapper sessionMapper,
                         SmsCodeMapper smsCodeMapper,
                         SmsSendLogMapper smsLogMapper) {
        this.userMapper = userMapper;
        this.identityMapper = identityMapper;
        this.roleMapper = roleMapper;
        this.userRoleMapper = userRoleMapper;
        this.sessionMapper = sessionMapper;
        this.smsCodeMapper = smsCodeMapper;
        this.smsLogMapper = smsLogMapper;
    }

    @Override
    public Optional<IdentityView> findIdentity(String provider, String identifier) {
        return Optional.ofNullable(identityMapper.findIdentity(provider, identifier));
    }

    @Override
    public Optional<IdentityView> findIdentity(long userId, String provider) {
        return Optional.ofNullable(identityMapper.findByUserAndProvider(userId, provider));
    }

    @Override
    public List<IdentityView> findIdentities(long userId, String provider) {
        return identityMapper.findByUserAndProviderAll(userId, provider);
    }

    @Override
    public boolean retireIdentity(long identityId, long now) {
        return identityMapper.retire(identityId, now) > 0;
    }

    @Override
    public Optional<UserView> findUser(long userId) {
        return Optional.ofNullable(userMapper.findUser(userId));
    }

    @Override
    public long createUser(String username, String status, String registerSource, long now) {
        SysUser user = SysUser.of(username, status, registerSource, now);
        userMapper.insert(user);
        return user.getId();
    }

    @Override
    public void activateUser(long userId, long now) {
        userMapper.activate(userId, now);
    }

    @Override
    public void touchLogin(long userId, long now) {
        userMapper.touchLogin(userId, now);
    }

    @Override
    public boolean bumpTokenVersion(long userId) {
        return userMapper.bumpTokenVersion(userId) > 0;
    }

    @Override
    public boolean deactivateUser(long userId, long now) {
        return userMapper.deactivate(userId, now) > 0;
    }

    @Override
    public void addIdentity(long userId, String provider, String identifier, boolean allowLogin, long now) {
        identityMapper.insert(SysUserIdentity.of(userId, provider, identifier, allowLogin, now));
    }

    @Override
    public Optional<Long> findRoleId(String roleCode) {
        return Optional.ofNullable(roleMapper.findIdByCode(roleCode));
    }

    @Override
    public void assignRole(long userId, long roleId, long now) {
        userRoleMapper.insert(SysUserRole.granted(userId, roleId, now));
    }

    @Override
    public boolean usernameExists(String username) {
        return userMapper.countByUsername(username) > 0;
    }

    @Override
    public Optional<MeView> findMe(long userId) {
        return Optional.ofNullable(userMapper.findMe(userId));
    }

    @Override
    public boolean updateUsername(long userId, String username, long now) {
        return userMapper.updateUsername(userId, username, now) == 1;
    }

    @Override
    public void updateNickname(long userId, String nickname) {
        userMapper.updateNickname(userId, nickname);
    }

    @Override
    public Optional<PasswordCredential> findPasswordCredential(String username) {
        return Optional.ofNullable(userMapper.findPasswordCredential(username));
    }

    @Override
    public Optional<PasswordCredential> findPasswordCredentialOfUser(long userId) {
        return Optional.ofNullable(userMapper.findPasswordCredentialOfUser(userId));
    }

    @Override
    public void setPassword(long userId, String credential, long now) {
        userMapper.upsertPassword(userId, credential, now);
    }

    @Override
    public Optional<Long> findUserIdByUsername(String username) {
        return Optional.ofNullable(userMapper.findIdByUsername(username));
    }

    @Override
    public boolean anyUserWithRole(String roleCode) {
        return roleMapper.countActiveUsersWithRole(roleCode) > 0;
    }

    @Override
    public Optional<Long> findAdminLackingPassword(String roleCode) {
        return Optional.ofNullable(roleMapper.findAdminLackingPassword(roleCode));
    }

    @Override
    public long openTicket(String ticket, String appid, String openid, String unionid,
                           long now, long expireAt) {
        LoginSession session = LoginSession.open(ticket, appid, openid, unionid, now, expireAt);
        sessionMapper.insert(session);
        return session.getId();
    }

    @Override
    public Optional<LoginTicket> findTicket(String ticket) {
        return Optional.ofNullable(sessionMapper.findByTicket(ticket));
    }

    @Override
    public void updateTicket(long id, String stage, String phone, Long userId, long now) {
        sessionMapper.updateStage(id, stage, phone, userId, now);
    }

    @Override
    public long saveSmsCode(String phone, String scene, String codeHash, String ticket,
                            long now, long expireAt, String requestIp) {
        SmsCode code = SmsCode.issue(phone, scene, codeHash, ticket, now, expireAt, requestIp);
        smsCodeMapper.insert(code);
        return code.getId();
    }

    @Override
    public Optional<SmsCodeView> findActiveSmsCode(String phone, String scene, long now) {
        return Optional.ofNullable(smsCodeMapper.findActive(phone, scene, now));
    }

    @Override
    public boolean consumeSmsCode(long id, long now) {
        return smsCodeMapper.consume(id, now) == 1;
    }

    @Override
    public void incrementSmsFail(long id) {
        smsCodeMapper.incrementFail(id);
    }

    @Override
    public void logSms(String phone, String scene, boolean ok, String errorCode, String requestIp, long now) {
        smsLogMapper.insert(ok
                ? SmsSendLog.ok(phone, scene, requestIp, now)
                : SmsSendLog.fail(phone, scene, errorCode, requestIp, now));
    }

    @Override
    public int countSmsByPhoneSince(String phone, long since) {
        return smsLogMapper.countByPhoneSince(phone, since);
    }

    @Override
    public int countSmsByIpSince(String requestIp, long since) {
        return smsLogMapper.countByIpSince(requestIp, since);
    }
}
