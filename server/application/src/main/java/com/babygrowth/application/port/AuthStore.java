package com.babygrowth.application.port;

import com.babygrowth.application.model.Views.IdentityView;
import com.babygrowth.application.model.Views.LoginTicket;
import com.babygrowth.application.model.Views.SmsCodeView;
import com.babygrowth.application.model.Views.UserView;
import java.util.Optional;

/**
 * 账号域的出站端口：账户、凭证、角色、登录票据、验证码、系统配置。
 *
 * <p>本期内聚成一个端口，是因为最小闭环只用到这几张表、且它们共享同一条事务边界；
 * 后续拆成 UserRepository / SessionRepository / SmsRepository 时，方法与调用点一一对应，成本很低。
 */
public interface AuthStore {

    Optional<IdentityView> findIdentity(String provider, String identifier);

    Optional<IdentityView> findIdentity(long userId, String provider);

    Optional<UserView> findUser(long userId);

    /** 建账户，返回自增主键。 */
    long createUser(String username, String status, String registerSource, long now);

    void activateUser(long userId, long now);

    void touchLogin(long userId, long now);

    void addIdentity(long userId, String provider, String identifier, boolean allowLogin, long now);

    Optional<Long> findRoleId(String roleCode);

    void assignRole(long userId, long roleId, long now);

    /** 该用户是否持有某角色（用于"会员默认配额"这类判定）。 */
    boolean hasRole(long userId, String roleCode);

    /** 用户名是否已被占用（生成默认用户名时先查再插，避免把事务打成 rollback-only）。 */
    boolean usernameExists(String username);

    /** 按用户名找账号（邀请按用户名定向时用）。找不到返回空，不是错误。 */
    Optional<Long> findUserIdByUsername(String username);

    /** 是否已有用户持有该系统角色（首个管理员自举用）。 */
    boolean anyUserWithRole(String roleCode);

    /** 写一条 login_session，返回主键。 */
    long openTicket(String ticket, String appid, String openid, String unionid, long now, long expireAt);

    Optional<LoginTicket> findTicket(String ticket);

    /** 推进票据阶段（sms_sent / done），同时可回填 phone、user_id。 */
    void updateTicket(long id, String stage, String phone, Long userId, long now);

    long saveSmsCode(String phone, String scene, String codeHash, String ticket,
                     long now, long expireAt, String requestIp);

    /** 取该手机号该场景下最新一条未使用、未过期的验证码。 */
    Optional<SmsCodeView> findActiveSmsCode(String phone, String scene, long now);

    /** CAS：只有未使用过的码才能被消费。返回 false 表示并发下已被别人用掉。 */
    boolean consumeSmsCode(long id, long now);

    void incrementSmsFail(long id);

    void logSms(String phone, String scene, boolean ok, String errorCode, String requestIp, long now);

    int countSmsByPhoneSince(String phone, long since);

    int countSmsByIpSince(String requestIp, long since);
}
