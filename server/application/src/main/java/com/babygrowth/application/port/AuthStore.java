package com.babygrowth.application.port;

import com.babygrowth.application.model.Views.IdentityView;
import com.babygrowth.application.model.Views.LoginTicket;
import com.babygrowth.application.model.Views.MeView;
import com.babygrowth.application.model.Views.PasswordCredential;
import com.babygrowth.application.model.Views.SmsCodeView;
import com.babygrowth.application.model.Views.UserView;
import java.util.List;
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

    /**
     * 某用户某通道的全部有效凭证。
     *
     * <p>换绑微信时必须用这个而不是 {@link #findIdentity(long, String)}：后者只取最新一条，
     * 而一个账号可能先后绑过两个微信，两行都是有效状态，只退役一条等于没换。
     */
    List<IdentityView> findIdentities(long userId, String provider);

    /** 软删一条凭证（{@code deleted_seq + 1}）。返回 false 表示已被别人退役过。 */
    boolean retireIdentity(long identityId, long now);

    Optional<UserView> findUser(long userId);

    /** 建账户，返回自增主键。 */
    long createUser(String username, String status, String registerSource, long now);

    void activateUser(long userId, long now);

    void touchLogin(long userId, long now);

    /**
     * 会话版本号 +1：换绑微信后让旧微信上还留着的 token 立刻失效。
     *
     * <p>没有它，"换绑"只做到一半：旧钥匙在过期前（默认 7 天）还能开门。
     *
     * @return {@code true} 表示确实 +1 了；false 说明账号不存在或已软删
     */
    boolean bumpTokenVersion(long userId);

    /**
     * 注销申请：把账号置为 {@code disabled} 并记下时间。
     *
     * @return {@code true} 表示这次真的从 active/pending 改成了 disabled；
     *         {@code false} 表示本来就是 disabled（重复提交，调用方按幂等处理，不该报错）
     */
    boolean deactivateUser(long userId, long now);

    void addIdentity(long userId, String provider, String identifier, boolean allowLogin, long now);

    Optional<Long> findRoleId(String roleCode);

    void assignRole(long userId, long roleId, long now);

    /** 该用户是否持有某角色（用于"会员默认配额"这类判定）。 */
    boolean hasRole(long userId, String roleCode);

    /** 用户名是否已被占用（生成默认用户名时先查再插，避免把事务打成 rollback-only）。 */
    boolean usernameExists(String username);

    /** 「我的」页读模型：用户名、昵称、注册来源、改名次数。 */
    Optional<MeView> findMe(long userId);

    /**
     * 改用户名，返回 false 表示"已经改过一次"或并发下被别人抢先。
     *
     * <p>用 CAS（{@code username_change_count = 0}）而不是先查再写：
     * 两个端同时点保存时，先查后写会让两次都成功，"只能改一次"就失效了。
     */
    boolean updateUsername(long userId, String username, long now);

    void updateNickname(long userId, String nickname);

    /**
     * 按用户名取密码凭证。
     *
     * <p>空值有两种含义——用户名不存在、或账号没设过密码——<b>调用方必须合并成同一个对外结果</b>。
     */
    Optional<PasswordCredential> findPasswordCredential(String username);

    /** 按 userId 取密码凭证：改密时校验旧密码用。 */
    Optional<PasswordCredential> findPasswordCredentialOfUser(long userId);

    /** 写密码凭证（有则改、无则插）。传的是哈希串，不是明文。 */
    void setPassword(long userId, String credential, long now);

    /** 按用户名找账号（邀请按用户名定向时用）。找不到返回空，不是错误。 */
    Optional<Long> findUserIdByUsername(String username);

    /** 是否已有用户持有该系统角色（首个管理员自举用）。 */
    boolean anyUserWithRole(String roleCode);

    /**
     * 找一个"有管理员角色但没设过密码"的账号。
     *
     * <p>存在的唯一原因是平滑升级：老版本的管理员是靠一次性激活码建的，没有密码。
     * 启动器发现这种账号会补一个随机密码到日志，否则他一重启就再也用密码登不进来了。
     */
    Optional<Long> findAdminLackingPassword(String roleCode);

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
