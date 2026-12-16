package io.github.lemnum.growth.application.auth;

import io.github.lemnum.growth.application.config.RuntimeEnv;
import io.github.lemnum.growth.application.error.BizException;
import io.github.lemnum.growth.application.model.Views.IdentityView;
import io.github.lemnum.growth.application.model.Views.LoginTicket;
import io.github.lemnum.growth.application.model.Views.PasswordCredential;
import io.github.lemnum.growth.application.model.Views.SmsCodeView;
import io.github.lemnum.growth.application.model.Views.UserView;
import io.github.lemnum.growth.application.port.AuthStore;
import io.github.lemnum.growth.application.port.CaptchaPort;
import io.github.lemnum.growth.application.port.PasswordHasher;
import io.github.lemnum.growth.application.port.SmsPort;
import io.github.lemnum.growth.application.port.SystemConfigPort;
import io.github.lemnum.growth.application.port.TokenPort;
import io.github.lemnum.growth.application.port.WechatPort;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 登录用例：静默登录 → 发短信 → 校验验证码。
 *
 * <p>三条入口共享一张 {@code login_session} 票据，因为"这次是哪个微信发起的"只能由服务端暂存：
 * openid 一旦由前端传就可伪造，伪造者能把自己的微信绑到别人账号上。
 *
 * <p>判定顺序（07 §1.2 / §1.4）是本文档里最容易写错的地方，实现时严格照表：
 * <b>准入只由邀请控制，而邀请有两种载体</b>（邀请码、被邀请的手机号）。没有有效邀请的
 * 手机号既收不到验证码（{@code 3003}），也建不了号——不存在"谁的手机号谁就能进"这条路。
 * 反过来，邀请检查只拦"新建账号"，绝不拦已存在的账号：把 {@code if (!hasInvite) reject}
 * 写在最前面，会把所有老用户和待激活用户一起挡在门外。
 */
@Service
public class AuthService {

    private static final Logger log = LoggerFactory.getLogger(AuthService.class);

    public static final String SCENE_LOGIN = "login";
    private static final String ROLE_NORMAL = "ROLE_NORMAL";
    private static final int CODE_LENGTH = 6;
    private static final int MAX_VERIFY_FAIL = 5;

    /**
     * 账号停用/注销时的对外文案。
     *
     * <p>自助注销与后台封禁在库里是同一个 {@code status='disabled'}，文案必须同时说得通，
     * 所以不写"已被管理员停用"——那会让自主注销的人以为自己被封号了。
     * 也不用"已删除"：数据还在，只是账号不能用了。
     */
    private static final String DISABLED_MESSAGE = "账号已注销或已停用，无法登录";

    /**
     * @param needPhone  true 表示还需要手机号验证（待激活账号 / 老用户找回）
     * @param needInvite true 表示这个微信还没有账号，且注册未开放——需要凭邀请码注册
     * @param ticket     登录票据，后续步骤都要带
     * @param token      已登录时返回
     */
    public record LoginResult(boolean needPhone, boolean needInvite, String ticket,
                              String token, Long userId) {

        static LoginResult needPhone(String ticket) {
            return new LoginResult(true, false, ticket, null, null);
        }

        static LoginResult needInvite(String ticket) {
            return new LoginResult(false, true, ticket, null, null);
        }

        static LoginResult loggedIn(String token, long userId) {
            return new LoginResult(false, false, null, token, userId);
        }
    }

    /**
     * 入口配置：未登录用户在登录页之前就能拿到的公开配置。
     *
     * <p>目前只有 {@code demoEnabled}（系统配置 {@code demo_mode_enabled}，默认关）。
     * 单独一个公开接口而不是塞进静默登录的响应：登录页、断网重试、密码登录等入口都常用得到，
     * 而静默登录要依赖微信 {@code code2session}，多一个失败分支就多一种"页面上看不到示例入口"。
     *
     * <p>值只有管理员能改（{@code PUT /api/admin/config}，权限码
     * {@code config.registration.write}）；这里只读，永远反映库里当前值。
     */
    public record EntryConfig(boolean demoEnabled) {
    }

    private final AuthStore store;
    private final WechatPort wechat;
    private final SmsPort smsPort;
    private final TokenPort tokens;
    private final SystemConfigPort config;
    private final CaptchaPort captcha;
    private final RegistrationInviteService inviteService;
    private final AccountCredentialService credentials;
    private final PasswordHasher passwordHasher;
    private final PasswordLoginThrottle throttle;
    private final Clock clock;
    private final String appid;
    private final int codeTtlSeconds;
    private final int ticketTtlSeconds;

    /**
     * 用户名不存在时用来"陪跑"的哈希串。
     *
     * <p>不陪跑的话，"用户名不存在"会在查库后立刻返回，而"密码错"要多花一次 PBKDF2 的时间。
     * 两者差着几十毫秒，攻击者靠响应时间就能把用户名枚举出来，1034 那句统一文案就白写了。
     * 启动时算一次，不要每次请求都算。
     */
    private final String dummyCredential;

    public AuthService(AuthStore store,
                       WechatPort wechat,
                       SmsPort smsPort,
                       TokenPort tokens,
                       SystemConfigPort config,
                       CaptchaPort captcha,
                       RegistrationInviteService inviteService,
                       AccountCredentialService credentials,
                       PasswordHasher passwordHasher,
                       PasswordLoginThrottle throttle,
                       Clock clock,
                       @Value("${app.wechat.appid:wx-local-dev}") String appid,
                       @Value("${app.sms.code-ttl-seconds:300}") int codeTtlSeconds,
                       @Value("${app.login.ticket-ttl-seconds:600}") int ticketTtlSeconds) {
        this.store = store;
        this.wechat = wechat;
        this.smsPort = smsPort;
        this.tokens = tokens;
        this.config = config;
        this.captcha = captcha;
        this.inviteService = inviteService;
        this.credentials = credentials;
        this.passwordHasher = passwordHasher;
        this.throttle = throttle;
        this.clock = clock;
        this.appid = RuntimeEnv.orEnv(appid, "WECHAT_APPID");
        this.codeTtlSeconds = codeTtlSeconds;
        this.ticketTtlSeconds = ticketTtlSeconds;
        this.dummyCredential = passwordHasher.hash("dummy-password-for-timing");
    }

    // ------------------------------------------------------------------ 密码登录

    /**
     * 用户名 + 密码登录。
     *
     * <p>给三种场景用：Web 管理端、将来接的其他客户端、以及"手机不在身边时用电脑看一眼"。
     * 小程序里它只是备选——正常路径仍然是微信静默登录（点一下就进，不用记密码）。
     *
     * <p><b>所有失败都报 1034「用户名或密码不正确」</b>，不区分用户名不存在 / 密码错 / 没设过密码。
     * 分开报等于给爆破者一个"这个用户名存在"的确认信号。
     *
     * <p>校验顺序不可调换：节流 → 查凭证 → 比密码 → 账号状态。
     * 把状态判断提到密码之前，会让"账号已停用"变成不需要密码就能探到的信息。
     *
     * <p><b>{@code bindWechatCode}</b> 是登录页那个"绑定当前微信"勾选框（默认勾上）。
     * 它解决一个很具体的困境：老账号是在别的手机上用密码建的，人在新手机上用密码登进来了，
     * 但这个微信并没有绑到账号上——下一次打开小程序，静默登录照样找不到人，又回到登录页。
     * 勾上它，这一步就顺手把微信绑上（语义是<b>换绑</b>：旧微信失去入口），下次点开直接进。
     *
     * <p>它放在密码校验<b>之后</b>执行，所以不需要 {@code rebindWechat} 那道 1038
     * （"必须先有密码"）的检查——密码刚刚就在手里验过。反过来，把绑定放在密码之前，
     * 等于用错的密码就能把别人的微信号抢走。
     */
    @Transactional
    public LoginResult loginByPassword(String username, String password, String requestIp,
                                       String bindWechatCode) {
        if (isBlank(username) || isBlank(password)) {
            throw BizException.badRequest(1034, "请输入用户名和密码");
        }
        String name = username.trim();
        throttle.checkBeforeAttempt(name, requestIp);

        long now = clock.millis();
        Optional<PasswordCredential> found = store.findPasswordCredential(name);
        if (found.isEmpty()) {
            // 陪跑一次哈希：把"用户名不存在"的耗时拉平到"密码错"，否则响应时间就是枚举器
            passwordHasher.matches(password, dummyCredential);
            throttle.recordFailure(name, requestIp);
            throw BizException.badRequest(1034, "用户名或密码不正确");
        }

        PasswordCredential credential = found.get();
        if (!passwordHasher.matches(password, credential.credential())) {
            throttle.recordFailure(name, requestIp);
            throw BizException.badRequest(1034, "用户名或密码不正确");
        }
        if (!credential.allowLogin()) {
            throw BizException.forbidden(3004, "该账号的密码登录已停用，请联系管理员");
        }
        if ("disabled".equals(credential.status())) {
            throw BizException.forbidden(3005, DISABLED_MESSAGE);
        }
        // 密码只有本人知道，输对了就是本人——pending 账号直接激活，不再要求额外验证
        if ("pending".equals(credential.status())) {
            store.activateUser(credential.userId(), now);
            log.info("密码登录激活 pending 账号 userId={}", credential.userId());
        }

        throttle.recordSuccess(name);
        store.touchLogin(credential.userId(), now);

        int version = credential.tokenVersion();
        if (!isBlank(bindWechatCode)) {
            // 绑成功会 token_version +1（旧微信上的会话立刻作废），所以要拿返回的新版本号签 token，
            // 否则这台刚登录的设备会拿着旧版本号，下一个请求就被自己踢掉
            version = credentials.replaceWechatAtLogin(credential.userId(), bindWechatCode);
            log.info("密码登录顺带绑定微信 userId={}", credential.userId());
        }
        return LoginResult.loggedIn(tokens.issue(credential.userId(), version), credential.userId());
    }

    // ------------------------------------------------------------------ 入口配置

    /** 公开只读：小程序在未登录时决定要不要展示示例入口。 */
    public EntryConfig entryConfig() {
        return new EntryConfig(demoModeEnabled());
    }

    /** 示例模式开关：默认关（库里没有这一行时返回 false）。 */
    private boolean demoModeEnabled() {
        return "true".equalsIgnoreCase(config.value("demo_mode_enabled"));
    }

    // ------------------------------------------------------------------ 静默登录

    /**
     * 小程序静默登录：{@code code2session} 换 openid，命中即登录，未命中发票据等手机号。
     */
    @Transactional
    public LoginResult silentLogin(String code) {
        long now = clock.millis();
        WechatPort.WechatSession session = wechat.exchange(code);
        if (session == null || isBlank(session.openid())) {
            throw new BizException(502, 9002, "微信登录失败，请重试");
        }
        String miniappIdentifier = appid + "_" + session.openid();

        Optional<IdentityView> miniapp = store.findIdentity("miniapp", miniappIdentifier);
        if (miniapp.isPresent()) {
            return loginExisting(miniapp.get().userId(), session, now);
        }

        // 小程序凭证未命中：unionid 已存在则补一条 miniapp 凭证（换了小程序/清了缓存都不会断）
        if (!isBlank(session.unionid())) {
            Optional<IdentityView> union = store.findIdentity("wechat_union", session.unionid());
            if (union.isPresent()) {
                store.addIdentity(union.get().userId(), "miniapp", miniappIdentifier, true, now);
                return loginExisting(union.get().userId(), session, now);
            }
        }

        // 全新用户：静默登录**永远不建号**，只给票据。
        // 建号只发生在"用户主动给出邀请凭证"的两条路上：输邀请码，或用被邀请的手机号收短信。
        // registration_open 是"平台整体开放注册"的应急开关，默认关；它不是这里的默认路径
        String ticket = openTicket(session.openid(), session.unionid(), now);
        if (registrationOpen()) {
            long userId = createAccount(session.openid(), session.unionid(), "self", now);
            store.touchLogin(userId, now);
            log.info("自助注册成功 userId={}（registration_open=true）", userId);
            // 刚建的账号 token_version 是列默认值 0
            return LoginResult.loggedIn(tokens.issue(userId, 0), userId);
        }
        return LoginResult.needInvite(ticket);
    }

    /**
     * 凭注册邀请码建号并登录。
     *
     * <p>顺序是"先建号、再占用名额"：名额占用是 CAS，失败会抛异常，整个事务回滚，
     * 刚建的账号也就没了——所以不需要先占名额再建号那套补偿逻辑。
     *
     * <p>如果这个微信已经建过号（重复提交），直接登录而不是报错：
     * 用户连点两次、或第一次响应超时重试，都会走到这里。
     */
    @Transactional
    public LoginResult registerByInvite(String code, String ticket) {
        long now = clock.millis();
        LoginTicket session = requireTicket(ticket, now);
        if (isBlank(session.openid())) {
            throw BizException.unauthorized(2002, "登录已超时，请重新进入小程序");
        }
        Optional<IdentityView> existing = store.findIdentity("miniapp", appid + "_" + session.openid());
        if (existing.isPresent()) {
            return loginExisting(existing.get().userId(), session.openid(), session.unionid(), now);
        }

        long userId = createAccount(session.openid(), session.unionid(), "invite", now);
        // 占用名额放在建号之后：CAS 失败会抛异常，整个事务回滚，刚建的账号也就没了
        inviteService.redeem(code, userId);
        store.touchLogin(userId, now);
        store.updateTicket(session.id(), "done", null, userId, now);
        return LoginResult.loggedIn(tokens.issue(userId, 0), userId);
    }

    private LoginResult loginExisting(long userId, WechatPort.WechatSession session, long now) {
        return loginExisting(userId, session.openid(), session.unionid(), now);
    }

    /**
     * 已存在账号的登录收尾（静默登录与邀请码注册共用）。
     *
     * <p>{@code pending} 的账号不能靠微信进来，必须先验证手机号——这是 07 §1.4 的 B 分支。
     * 它只在"绑了手机号的邀请"下出现；纯邀请码注册的账号建号即 active。
     */
    private LoginResult loginExisting(long userId, String openid, String unionid, long now) {
        UserView user = store.findUser(userId)
                .orElseThrow(() -> BizException.forbidden(3001, "账号不存在，请联系管理员"));
        if (user.disabled()) {
            throw BizException.forbidden(3001, DISABLED_MESSAGE);
        }
        if (user.pending()) {
            return LoginResult.needPhone(openTicket(openid, unionid, now));
        }
        syncUnion(userId, unionid, now);
        store.touchLogin(userId, now);
        return LoginResult.loggedIn(tokens.issue(userId, user.tokenVersion()), userId);
    }

    /**
     * unionid 一致性：库里没有就补，有才比对，不一致直接拒绝。
     *
     * <p>不能写成"必须一致"——个人主体拿不到 unionid，字段为 NULL；将来主体升级后，
     * 第一批用户会因为"库里没有、这次有"被判定不一致而全部踢出登录。
     */
    private void syncUnion(long userId, String unionid, long now) {
        if (isBlank(unionid)) {
            return;
        }
        Optional<IdentityView> existing = store.findIdentity(userId, "wechat_union");
        if (existing.isEmpty()) {
            store.addIdentity(userId, "wechat_union", unionid, true, now);
            return;
        }
        if (!existing.get().identifier().equals(unionid)) {
            throw BizException.forbidden(3002, "该微信已绑定其他账号，请联系管理员");
        }
    }

    private String openTicket(String openid, String unionid, long now) {
        String ticket = UUID.randomUUID().toString().replace("-", "");
        store.openTicket(ticket, appid, openid, unionid, now, now + ticketTtlSeconds * 1000L);
        return ticket;
    }

    // ------------------------------------------------------------------ 发短信

    /**
     * 发送登录验证码。
     *
     * <p>只做"多步独立写入"，不套一个大事务：其中包含调运营商（事务内禁止 IO）。
     * 顺序不可调换：图形验证 → 票据 → 手机号 → 账号分流 → 频控 → 落库 → 发送 → 日志。
     *
     * @return 前端可用的重发倒计时（秒）
     */
    public int sendLoginCode(String phone, String ticket, String captchaToken, String requestIp) {
        if (!captcha.consume(captchaToken)) {
            throw BizException.badRequest(1001, "验证已过期，请刷新后重试");
        }
        long now = clock.millis();
        LoginTicket session = requireTicket(ticket, now);
        if (!phone.matches("^1[3-9]\\d{9}$")) {
            throw BizException.badRequest(1002, "手机号格式不正确");
        }

        checkAccountAllowsSms(phone);

        int interval = intConfig("sms_interval_seconds", 60);
        if (store.countSmsByPhoneSince(phone, now - interval * 1000L) > 0) {
            throw BizException.tooManyRequests(6001, "发送过于频繁，请 " + interval + " 秒后再试");
        }
        if (store.countSmsByPhoneSince(phone, now - 24 * 3600_000L) >= intConfig("sms_daily_per_phone", 5)) {
            throw BizException.tooManyRequests(6002, "该手机号今日获取验证码次数已达上限");
        }
        if (!isBlank(requestIp)
                && store.countSmsByIpSince(requestIp, now - 3600_000L) >= intConfig("sms_hourly_per_ip", 10)) {
            throw BizException.tooManyRequests(6003, "网络环境请求过于频繁，请稍后再试");
        }

        String code = randomCode();
        store.saveSmsCode(phone, SCENE_LOGIN, sha256(phone + ":" + code), ticket,
                now, now + codeTtlSeconds * 1000L, requestIp);

        try {
            smsPort.sendLoginCode(phone, code);
        } catch (RuntimeException ex) {
            store.logSms(phone, SCENE_LOGIN, false, ex.getClass().getSimpleName(), requestIp, clock.millis());
            log.warn("验证码发送失败 phone={}", mask(phone), ex);
            throw new BizException(500, 9001, "验证码发送失败，请稍后重试");
        }
        store.logSms(phone, SCENE_LOGIN, true, null, requestIp, clock.millis());
        store.updateTicket(session.id(), "sms_sent", phone, null, clock.millis());
        return interval;
    }

    /**
     * 发短信前的账号分流（01 §1 那张表）。
     *
     * <p>关键：只有"凭证不存在 + 这个号没被邀请"才拦；凭证存在时按 allow_login / 账号状态分流，
     * 与邀请、注册开关都无关。
     *
     * <p><b>为什么"没邀请"要在发码这一步就拦</b>：短信是花钱的，也是骚扰面。放到"校验验证码"
     * 那一步才拒绝，等于先给对方发一条短信、再告诉他不许进——而且他还会反复点"获取验证码"
     * 试图让它成功。准入判定必须发生在第一个不可逆动作之前。
     */
    private void checkAccountAllowsSms(String phone) {
        Optional<IdentityView> identity = store.findIdentity("phone", phone);
        if (identity.isEmpty()) {
            // 手机号是邀请的载体，不是"自助注册"的开关：没有一条有效邀请，连码都发不出去
            if (!inviteService.hasUsablePhoneInvite(phone)) {
                throw BizException.forbidden(3003, RegistrationInviteService.NO_PHONE_INVITE_MESSAGE);
            }
            return;
        }
        if (!identity.get().allowLogin()) {
            throw BizException.forbidden(3004, "该手机号登录已停用，请联系管理员");
        }
        UserView user = store.findUser(identity.get().userId())
                .orElseThrow(() -> BizException.forbidden(3003, "账号未开通，请联系管理员"));
        if (user.disabled()) {
            throw BizException.forbidden(3005, DISABLED_MESSAGE);
        }
    }

    // ------------------------------------------------------------------ 校验验证码

    /**
     * 校验验证码并登录/建号。
     *
     * <p>整个分支表（07 §1.4 A–F）必须按顺序判断，顺序错一条就会出现
     * "老用户被邀请检查挡住"或"手机号被绑到别人的新微信上"。
     */
    @Transactional
    public LoginResult verifyLoginCode(String phone, String code, String ticket, String requestIp) {
        return verifyLoginCode(phone, code, ticket, requestIp, null);
    }

    /**
     * 同上，外加"把当前微信绑到这个账号上"的开关（登录页默认勾上）。
     *
     * <p>手机号既是<b>邀请的载体</b>又是<b>本人的凭据</b>：管理员按号码发邀请时，这个号码
     * 就是"证明你是你"的东西，所以用户不用再输一次邀请码。与此同时这个微信已经由
     * {@code wx.login} 换成了 {@code login_ticket} 里的 openid。**顺手绑上**之后，
     * 他下次打开小程序直接静默登录，不必再收一次短信——不绑的话每次打开都要走一遍发码流程，
     * 既是短信成本，也是"怎么又要验证码"这类投诉的来源。
     *
     * <p>三个必须守住的地方：
     * <ul>
     *   <li><b>只对老账号生效</b>。新建账号那条路本来就会把 openid 写进身份表
     *       （{@code createAccount}），而那里不能关：小程序里它是这个账号唯一能再次进入的方式。</li>
     *   <li><b>语义是换绑</b>。旧微信失去入口、旧 token 立刻失效——追加绑定会让
     *       "我以为换掉了、其实旧微信还能进"变成真的问题。</li>
     *   <li><b>撞号整次失败</b>（409/5013）。静默跳过会让用户以为绑上了，下次打开又回登录页。</li>
     * </ul>
     *
     * <p>绑定放在验证码校验<b>之后</b>：验证码都没过的人，不该有能力改变任何绑定关系。
     *
     * @param bindWechat 是否绑定当前微信；{@code null} 按 {@code true} 处理（默认行为）
     */
    @Transactional
    public LoginResult verifyLoginCode(String phone, String code, String ticket, String requestIp,
                                       Boolean bindWechat) {
        long now = clock.millis();
        LoginTicket session = requireTicket(ticket, now);

        SmsCodeView row = store.findActiveSmsCode(phone, SCENE_LOGIN, now)
                .orElseThrow(() -> BizException.badRequest(1003, "验证码已过期，请重新获取"));
        if (!row.codeHash().equals(sha256(phone + ":" + code))) {
            store.incrementSmsFail(row.id());
            if (row.verifyFailCount() + 1 >= MAX_VERIFY_FAIL) {
                store.consumeSmsCode(row.id(), now);
            }
            throw BizException.badRequest(1004, "验证码不正确");
        }
        if (!store.consumeSmsCode(row.id(), now)) {
            throw BizException.conflict(5001, "验证码已被使用，请重新获取");
        }

        long userId;
        // 老账号带自己的版本号（可能换绑过），新建账号是列默认值 0
        int version = 0;
        Optional<IdentityView> identity = store.findIdentity("phone", phone);
        if (identity.isPresent()) {
            IdentityView credential = identity.get();
            if (!credential.allowLogin()) {
                throw BizException.forbidden(3004, "该手机号登录已停用，请联系管理员");
            }
            UserView user = store.findUser(credential.userId())
                    .orElseThrow(() -> BizException.forbidden(3003, "账号未开通，请联系管理员"));
            if (user.disabled()) {
                throw BizException.forbidden(3005, DISABLED_MESSAGE);
            }
            if (user.pending()) {
                store.activateUser(user.id(), now);
            }
            userId = user.id();
            version = user.tokenVersion();

            // 默认把这个微信绑到账号上。换绑会 +1 会话版本号，所以版本号要从返回值取，
            // 否则这台刚登录的设备拿着旧版本号，下一个请求就被自己踢掉（401/2003）
            if ((bindWechat == null || bindWechat) && !isBlank(session.openid())) {
                version = credentials.replaceWechatAtLogin(userId, session.openid(), session.unionid());
                log.info("手机号登录顺带绑定微信 userId={}", userId);
            }
        } else {
            // 手机号未绑定任何账号 → 它必须带着一条有效邀请才能建号。
            // 与发码那一关判的是同一件事，但这里必须再判一次：发码与校验之间可能过去几分钟，
            // 邀请可能已经被（同一个号的另一个请求）用掉了，也可能被管理员撤销了
            if (!inviteService.hasUsablePhoneInvite(phone)) {
                throw BizException.forbidden(3003, RegistrationInviteService.NO_PHONE_INVITE_MESSAGE);
            }
            // F：这个微信已经绑在别的账号上，不允许把手机号并过去。
            // 文案对准真实原因（是"这个微信"有主了，不是"这个手机号"被占了），
            // 否则用户会一直换手机号重试
            if (!isBlank(session.openid())
                    && store.findIdentity("miniapp", appid + "_" + session.openid()).isPresent()) {
                throw BizException.forbidden(3006, "这个微信已经绑定了别的账号，请用原来的账号打开");
            }
            userId = createAccount(phone, session, now);
            // 占名额放在建号之后：CAS 失败会抛异常，整个事务回滚，刚建的账号也就没了。
            // 顺序反过来（先占名额再建号）则需要在建号失败时补偿一次退回，那是自找的分支
            inviteService.redeemByPhone(phone, userId);
        }

        store.touchLogin(userId, now);
        store.updateTicket(session.id(), "done", phone, userId, now);
        return LoginResult.loggedIn(tokens.issue(userId, version), userId);
    }

    /**
     * 建号事务。
     *
     * <p>第 3 条（同时写 miniapp 凭证）最容易漏：漏了以后这个用户下次打开小程序仍然静默登录失败，
     * 又要发一次短信——这是短信成本翻倍的头号原因，且测试账号只登一次，几乎发现不了。
     */
    /**
     * 手机号建号事务。
     *
     * <p>{@code registerSource} 记 {@code invite} 而不是 {@code self}：这条路的<b>前提</b>是
     * 这个号码被管理员邀请过（{@code registration_invite.channel='phone'}）。准入仍然由邀请决定，
     * 手机号只是兑现邀请的方式。这个值只用于排障（"这个号哪来的"），不参与任何判定。
     *
     * <p>第 3 条（同时写 miniapp 凭证）最容易漏：漏了以后这个用户下次打开小程序仍然静默登录失败，
     * 又要发一次短信——这是短信成本翻倍的头号原因，且测试账号只登一次，几乎发现不了。
     */
    private long createAccount(String phone, LoginTicket session, long now) {
        long userId = createAccount(session.openid(), session.unionid(), "invite", now);
        store.addIdentity(userId, "phone", phone, true, now);
        return userId;
    }

    /**
     * 不带手机号的建号（邀请码注册 / 开放注册）。
     *
     * <p>第 2 条（同时写 miniapp 凭证）最容易漏：漏了以后这个用户下次打开小程序仍然静默登录失败，
     * 又要走一次注册——这是"每次打开都让你输邀请码"的头号原因。
     *
     * <p>{@code registerSource} 由入口决定：{@code self} 是开放注册，{@code invite} 是凭码注册。
     * 这个值只在排障时有用（"这个号哪来的"），不参与任何判定。
     */
    private long createAccount(String openid, String unionid, String registerSource, long now) {
        String username = nextUsername();
        long userId = store.createUser(username, "active", registerSource, now);
        if (!isBlank(openid)) {
            store.addIdentity(userId, "miniapp", appid + "_" + openid, true, now);
        }
        if (!isBlank(unionid)) {
            store.addIdentity(userId, "wechat_union", unionid, true, now);
        }
        long roleId = store.findRoleId(ROLE_NORMAL)
                .orElseThrow(() -> new IllegalStateException("缺少系统角色 ROLE_NORMAL，迁移未执行？"));
        store.assignRole(userId, roleId, now);
        return userId;
    }

    /** {@code user_} + 8 位随机数字；撞了就重试，3 次仍撞则退化为时间戳尾号。 */
    private String nextUsername() {
        for (int i = 0; i < 3; i++) {
            String candidate = "user_" + String.format("%08d", new SecureRandom().nextInt(100_000_000));
            if (!store.usernameExists(candidate)) {
                return candidate;
            }
        }
        return "user_" + (clock.millis() % 100_000_000L);
    }

    // ------------------------------------------------------------------ 公共

    /** 校验 token 并返回它声明的事实（谁 + 哪一代会话）；验签失败或过期返回 empty。 */
    public Optional<TokenPort.Claims> authenticate(String token) {
        return tokens.verify(token);
    }

    /**
     * 续期：拿一张有效期内的 token 换一张新的。
     *
     * <p><b>为什么需要它</b>：token 7 天到期且没有刷新机制，到期后只能重新走静默登录——
     * 而静默登录认的是微信 openid。**用用户名密码进来的账号如果没绑微信，静默登录永远命不中**
     * （第 8 天开始每次打开都得重新输密码）。续期把"还在用的人"和"换了设备的人"区分开：
     * 只要 7 天内打开过一次，登录态就一直续着。
     *
     * <p>它<b>不该被写成"随便给个 userId 就发 token"</b>：必须由拦截器先验签并核对
     * {@code status} 与 {@code token_version}（{@link #requireActive}），再拿库里的**当前**版本号
     * 重新签发。否则一张被换绑作废的旧 token 也能续出新的来，"换绑即踢人"就白做了。
     * 过期时间从续的那一刻重新算，这就是"滑动过期"。
     */
    public LoginResult refreshToken(long userId) {
        UserView user = store.findUser(userId)
                .orElseThrow(() -> BizException.unauthorized(2001, "账号不存在，请重新进入小程序"));
        if (user.disabled()) {
            throw BizException.unauthorized(2001, "账号已注销，请重新进入小程序");
        }
        log.debug("token 续期：userId={}", userId);
        return LoginResult.loggedIn(tokens.issue(user.id(), user.tokenVersion()), user.id());
    }

    /**
     * 当前账号的闸门：拦截器每个请求都会调它。
     *
     * <p><b>注销必须在这里拦</b>：token 是无状态的，签发出去就撤不回，
     * 有效期还有 7 天。如果只把 {@code status} 改成 disabled，旧 token 在过期前依然畅通——
     * 平板上的会话不会跟着手机一起消失，"注销"就变成了假动作。
     * 把判断放在每个请求都要过的这里，注销即刻生效，不需要维护黑名单。
     *
     * <p><b>会话版本号也在这里比</b>：换绑微信没有可查的状态位——旧微信上的会话和账号状态
     * 完全一致，唯一不同的是"那张 token 是换绑之前签的"。版本号一个等值比较就把这件事说清了，
     * 而且和 status 走的是同一次查询，零额外开销。
     *
     * <p>抛 401 而不是 403：401 的语义是"这个人不再被认可"，前端据此清本地会话回首页；
     * 403 会被当成"有登录但没权限"，页面只会弹一句提示，人还留在原地反复重试。
     */
    public UserView requireActive(TokenPort.Claims claims) {
        UserView user = store.findUser(claims.userId())
                .orElseThrow(() -> BizException.unauthorized(2001, "账号不存在，请重新进入小程序"));
        if (user.disabled()) {
            throw BizException.unauthorized(2001, "账号已注销，请重新进入小程序");
        }
        if (claims.version() != user.tokenVersion()) {
            throw BizException.unauthorized(2003, "登录状态已失效，请重新进入小程序");
        }
        return user;
    }

    /**
     * 只看账号状态的版本，给不需要比对会话版本号的调用方用（目前是各处的资料读取）。
     *
     * <p>它<b>不能</b>替代 {@link #requireActive}：少了版本比对，换绑之后旧微信还能读资料。
     * 拦截器必须用前者，后者只是"我手上已经有 userId，想再确认账号还在"的便利方法。
     */
    public UserView me(long userId) {
        UserView user = store.findUser(userId)
                .orElseThrow(() -> BizException.unauthorized(2001, "账号不存在，请重新进入小程序"));
        if (user.disabled()) {
            throw BizException.unauthorized(2001, "账号已注销，请重新进入小程序");
        }
        return user;
    }

    private LoginTicket requireTicket(String ticket, long now) {
        if (isBlank(ticket)) {
            throw BizException.unauthorized(2002, "登录已超时，请重新进入小程序");
        }
        LoginTicket session = store.findTicket(ticket)
                .orElseThrow(() -> BizException.unauthorized(2002, "登录已超时，请重新进入小程序"));
        if (session.expireAt() < now) {
            throw BizException.unauthorized(2002, "登录已超时，请重新进入小程序");
        }
        return session;
    }

    /**
     * 静默登录的自助注册开关：{@code wx.login} 换到 openid、库里没有这个人时，直接建号。
     *
     * <p>默认关，而且<b>在产品里不该打开</b>。准入的设计是"必须有一条邀请"——邀请码或被邀请的手机号。
     * 打开它等于"任何微信点开小程序就有一个账号"，两种邀请都成了摆设，注册门槛直接消失。
     * 保留这个开关只是为了应急（比如邀请系统故障时临时放人进来），不是常规路径。
     */
    private boolean registrationOpen() {
        return "true".equalsIgnoreCase(config.value("registration_open"));
    }

    private int intConfig(String key, int fallback) {
        String raw = config.value(key);
        if (isBlank(raw)) {
            return fallback;
        }
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException ex) {
            log.warn("配置 {} 不是整数：{}，使用默认值 {}", key, raw, fallback);
            return fallback;
        }
    }

    private static String randomCode() {
        int value = new SecureRandom().nextInt(1_000_000);
        return String.format("%0" + CODE_LENGTH + "d", value);
    }

    private static String sha256(String input) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(input.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("JVM 缺少 SHA-256", ex);
        }
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private static String mask(String phone) {
        return phone == null || phone.length() < 7
                ? "***"
                : phone.substring(0, 3) + "****" + phone.substring(phone.length() - 4);
    }
}
