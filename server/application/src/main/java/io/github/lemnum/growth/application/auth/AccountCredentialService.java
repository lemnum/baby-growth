package io.github.lemnum.growth.application.auth;

import io.github.lemnum.growth.application.config.RuntimeEnv;
import io.github.lemnum.growth.application.error.BizException;
import io.github.lemnum.growth.application.model.Views.IdentityView;
import io.github.lemnum.growth.application.model.Views.MeView;
import io.github.lemnum.growth.application.model.Views.PasswordCredential;
import io.github.lemnum.growth.application.model.Views.RebindView;
import io.github.lemnum.growth.application.model.Views.UserView;
import io.github.lemnum.growth.application.port.AuthStore;
import io.github.lemnum.growth.application.port.PasswordHasher;
import io.github.lemnum.growth.application.port.TokenPort;
import io.github.lemnum.growth.application.port.WechatPort;
import java.time.Clock;
import java.util.Optional;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 账号凭证：设/改密码、绑定微信。
 *
 * <p><b>一个账号要有两条腿</b>。微信注册的账号只有 openid，换手机或清缓存就进不来；
 * 密码注册的账号只有密码，手机上每次都要打字。两个都补上，才叫"这个账号是我的"。
 * {@code MeView} 里的 {@code hasPassword} / {@code wechatBound} 就是给前端看的"缺哪条腿"。
 *
 * <p><b>绑定微信 = 免密登录</b>：绑完之后，这个微信号打开小程序时 {@code silentLogin} 直接命中
 * miniapp 凭证，不再需要密码。所以它同时是"第二因素"和"日常入口"——
 * 用户说的"登录一次绑上，以后不用输密码"就是这条路径。
 *
 * <p><b>不做解绑微信</b>：解绑后如果账号没有密码，这个人就永久进不来了，而我们没有任何
 * 找回手段（没有短信通道）。"不能解绑"是一个刻意的不对称：绑错可以改密码后重新登录，
 * 解错就再也回不来。
 *
 * <p><b>但允许换绑</b>（{@link #rebindWechat}）：换手机、换微信号是真实需求，
 * "只能追加不能替换"会让旧手机一直保留入口。换绑是"替换"而不是"追加"，
 * 并且要求账号已有密码——否则换完旧微信一掉出，人就被锁在门外了。
 */
@Service
public class AccountCredentialService {

    private static final Logger log = LoggerFactory.getLogger(AccountCredentialService.class);

    private static final int PASSWORD_MIN = 8;
    private static final int PASSWORD_MAX = 64;

    /**
     * 弱密码黑名单。不做复杂度强制（大小写+符号）——那只会让人写 {@code Password1!}
     * 然后贴在显示器上。挡掉"一眼可猜"的，剩下的靠长度和登录限流。
     */
    private static final Set<String> WEAK_PASSWORDS = Set.of(
            "12345678", "123456789", "1234567890", "password", "passw0rd",
            "qwertyui", "abc12345", "admin123", "iloveyou", "88888888");

    private final AuthStore store;
    private final PasswordHasher hasher;
    private final WechatPort wechat;
    private final TokenPort tokens;
    private final Clock clock;
    private final String appid;

    public AccountCredentialService(AuthStore store,
                                    PasswordHasher hasher,
                                    WechatPort wechat,
                                    TokenPort tokens,
                                    Clock clock,
                                    @Value("${app.wechat.appid:wx-local-dev}") String appid) {
        this.store = store;
        this.hasher = hasher;
        this.wechat = wechat;
        this.tokens = tokens;
        this.clock = clock;
        this.appid = RuntimeEnv.orEnv(appid, "WECHAT_APPID");
    }

    /**
     * 设置或修改密码。
     *
     * <p>已设过密码时必须提供正确的旧密码——否则拿到别人登录态的人可以直接改密，
     * 把真正的所有者锁在外面。没设过密码（微信注册的账号）直接设，不需要旧密码。
     *
     * @param oldPassword 首次设置密码时可为空
     */
    @Transactional
    public MeView setPassword(long userId, String oldPassword, String newPassword) {
        validatePassword(userId, newPassword);

        Optional<PasswordCredential> existing = store.findPasswordCredentialOfUser(userId);
        if (existing.isPresent()) {
            if (oldPassword == null || oldPassword.isBlank()
                    || !hasher.matches(oldPassword, existing.get().credential())) {
                throw BizException.badRequest(1035, "原密码不正确");
            }
        }

        store.setPassword(userId, hasher.hash(newPassword), clock.millis());
        log.info("密码已{} userId={}", existing.isPresent() ? "修改" : "设置", userId);
        return me(userId);
    }

    /**
     * 把当前微信绑到当前账号上。
     *
     * <p>{@code code} 是 {@code wx.login} 拿到的临时码，必须由前端现取——
     * 让前端直接传 openid 等于让它可以把自己绑到任意账号。
     *
     * <p><b>已经绑过别的账号要报 5013 而不是静默覆盖</b>：家庭场景里一台平板全家用，
     * 妈妈点"绑定微信"时绑的往往是爸爸已经绑过的那个微信号。静默覆盖会让爸爸下次打开
     * 直接进了妈妈的账号，而且没有任何提示。
     */
    @Transactional
    public MeView bindWechat(long userId, String code) {
        if (code == null || code.isBlank()) {
            throw BizException.badRequest(1037, "微信授权已失效，请重新进入小程序");
        }
        WechatPort.WechatSession session = wechat.exchange(code);
        if (session == null || session.openid() == null || session.openid().isBlank()) {
            throw new BizException(502, 9002, "微信登录失败，请重试");
        }

        long now = clock.millis();
        String identifier = appid + "_" + session.openid();
        Optional<IdentityView> existing = store.findIdentity("miniapp", identifier);
        if (existing.isPresent()) {
            if (existing.get().userId() == userId) {
                return me(userId);   // 幂等：已经绑的就是自己，重复点不算错
            }
            throw BizException.conflict(5013, "这个微信已经绑定了其他账号");
        }

        if (session.unionid() != null && !session.unionid().isBlank()) {
            Optional<IdentityView> union = store.findIdentity("wechat_union", session.unionid());
            if (union.isPresent() && union.get().userId() != userId) {
                throw BizException.conflict(5013, "这个微信已经绑定了其他账号");
            }
            if (union.isEmpty()) {
                store.addIdentity(userId, "wechat_union", session.unionid(), true, now);
            }
        }

        store.addIdentity(userId, "miniapp", identifier, true, now);
        log.info("绑定微信 userId={}", userId);
        return me(userId);
    }

    /**
     * 换绑微信：把当前微信变成这个账号的登录入口，并退役之前绑过的那些。
     *
     * <p>与 {@link #bindWechat} 的唯一区别是**换绑会退役旧的**。追加绑定会让
     * "我以为换掉了、其实旧手机还能进"变成一个真实的账号安全问题。
     *
     * <p>三条不变量：
     * <ul>
     *   <li><b>必须有密码</b>（1038）。换绑后旧微信立刻失去入口，账号要是再没有密码，
     *       换台设备就永久进不来——这个项目没有任何找回通道。</li>
     *   <li><b>先查归属、再退役</b>。顺序反了就是"先把人锁在门外，再告诉他这个微信绑不了"。</li>
     *   <li><b>unionid 一起换</b>。漏了它，新微信下次静默登录会在 {@code syncUnion} 判
     *       3002，表现是"绑成功了但进不去"；旧 union 行不退役，旧微信还能从 union 分支登回来。</li>
     * </ul>
     *
     * <p><b>换完还要踢人</b>：退役凭证只是让旧微信"下次登录进不来"，它手里那张 token
     * 还在有效期内。所以这里连带 {@code token_version + 1}，旧微信下一个请求就是 401。
     * 代价是<b>当前这台设备也在被踢的范围内</b>（它用的也是旧版本 token），
     * 因此返回里带一张刚签的新 token——不回的话，换绑成功的那一刻用户自己先掉线。
     */
    @Transactional
    public RebindView rebindWechat(long userId, String code) {
        if (store.findPasswordCredentialOfUser(userId).isEmpty()) {
            throw BizException.badRequest(1038, "请先设置密码，再换绑微信");
        }
        return doReplace(userId, code);
    }

    /**
     * 密码登录时顺带绑定当前微信（登录页那个默认勾选的选项）。
     *
     * <p>与 {@link #rebindWechat} 同一套动作，只少了 1038 这一道：密码刚刚在
     * {@code loginByPassword} 里验过，前置条件天然满足。反过来，如果把调用放到密码校验之前，
     * 输错密码的人就能把这个微信号绑到别人账号上。
     *
     * <p>返回新版本号而不是整包资料：调用方还要拿它去签 token，多给一个 {@code MeView}
     * 只会让登录响应里出现两份"当前账号"。
     *
     * @return 换绑后的会话版本号（未发生变化时返回原值）
     */
    @Transactional
    public int replaceWechatAtLogin(long userId, String code) {
        doReplace(userId, code);
        return currentVersion(userId);
    }

    /**
     * 同上，但手上已经是 openid / unionid 而不是一次性 code。
     *
     * <p>手机号验证码登录走这一支：{@code login_ticket} 是 {@code silentLogin} 建的，
     * 里面本来就存着 openid，没必要让前端再 {@code wx.login} 换一张 code 回来
     * （多一次微信侧往返，还多一个"取不到 code 就登不进去"的失败分支）。
     *
     * <p><b>这里不查 1038</b>（"必须先有密码"）：手机号本身就是这个账号的凭证，
     * 换掉微信之后人还能用手机号进来，不存在 {@code rebindWechat} 要防的那种永久锁死。
     */
    @Transactional
    public int replaceWechatAtLogin(long userId, String openid, String unionid) {
        doReplace(userId, openid, unionid);
        return currentVersion(userId);
    }

    /**
     * 换绑的实体：校验微信归属 → 退役旧的 → 写入新的 → 递增会话版本号。
     *
     * <p>返回 {@code RebindView} 是因为两个调用方的出口不同（换绑要回资料+token，
     * 登录只要版本号），但动作完全相同；把它拆成两份实现，迟早只改一处。
     */
    private RebindView doReplace(long userId, String code) {
        if (code == null || code.isBlank()) {
            throw BizException.badRequest(1037, "微信授权已失效，请重新进入小程序");
        }

        WechatPort.WechatSession session = wechat.exchange(code);
        if (session == null || session.openid() == null || session.openid().isBlank()) {
            throw new BizException(502, 9002, "微信登录失败，请重试");
        }
        return doReplace(userId, session.openid(), session.unionid());
    }

    /**
     * 换绑的实体：手上已经有 openid / unionid，不再去微信侧换。
     *
     * <p>拆成这一层是因为两个来源都要用同一套动作——前端现取的 {@code code}（换绑、密码登录带绑定），
     * 以及 {@code login_ticket} 里已经存好的 openid（手机号验证码登录）。写成两份实现，
     * 迟早只改一处，而漏掉的多半是"退役 union 行"这种不显眼的步骤。
     */
    private RebindView doReplace(long userId, String openid, String unionidRaw) {
        if (openid == null || openid.isBlank()) {
            throw BizException.badRequest(1037, "微信授权已失效，请重新进入小程序");
        }

        long now = clock.millis();
        String identifier = appid + "_" + openid;
        String unionid = (unionidRaw == null || unionidRaw.isBlank()) ? null : unionidRaw;

        // 1. 归属校验必须在退役之前
        Optional<IdentityView> target = store.findIdentity("miniapp", identifier);
        if (target.isPresent() && target.get().userId() != userId) {
            throw BizException.conflict(5013, "这个微信已经绑定了其他账号");
        }
        boolean sameMiniapp = target.isPresent();

        boolean sameUnion = false;
        if (unionid != null) {
            Optional<IdentityView> union = store.findIdentity("wechat_union", unionid);
            if (union.isPresent() && union.get().userId() != userId) {
                throw BizException.conflict(5013, "这个微信已经绑定了其他账号");
            }
            sameUnion = union.isPresent();
        }

        // 2. 幂等：当前微信本来就是这个账号的，且 unionid 对得上，不必重写、也不必踢人
        if (sameMiniapp && (unionid == null || sameUnion)) {
            return new RebindView(me(userId), tokens.issue(userId, currentVersion(userId)));
        }

        // 3. 退役旧的。union 通道无条件清理：新微信没有 unionid（个人主体拿不到）时，
        //    留着旧的那行等于旧微信还能从 union 分支登回来，换绑就白做了。
        for (IdentityView row : store.findIdentities(userId, "miniapp")) {
            if (!row.identifier().equals(identifier)) {
                store.retireIdentity(row.id(), now);
            }
        }
        for (IdentityView row : store.findIdentities(userId, "wechat_union")) {
            if (unionid == null || !row.identifier().equals(unionid)) {
                store.retireIdentity(row.id(), now);
            }
        }

        // 4. 写入新的
        if (!sameMiniapp) {
            store.addIdentity(userId, "miniapp", identifier, true, now);
        }
        if (unionid != null && !sameUnion) {
            store.addIdentity(userId, "wechat_union", unionid, true, now);
        }

        // 5. 踢人：旧微信手里那张 token 版本号落后一位，下一个请求即 401
        store.bumpTokenVersion(userId);
        store.touchLogin(userId, now);
        log.info("换绑微信 userId={}", userId);

        // 6. 回一张新 token。此刻库里已是新版本号，所以必须先读回来再签
        return new RebindView(me(userId), tokens.issue(userId, currentVersion(userId)));
    }

    // ------------------------------------------------------------------ 内部

    private int currentVersion(long userId) {
        return store.findUser(userId)
                .map(UserView::tokenVersion)
                .orElseThrow(() -> BizException.unauthorized(2001, "账号不存在，请重新进入小程序"));
    }

    private void validatePassword(long userId, String password) {
        if (password == null || password.length() < PASSWORD_MIN || password.length() > PASSWORD_MAX) {
            throw BizException.badRequest(1036, "密码需 " + PASSWORD_MIN + "–" + PASSWORD_MAX + " 位");
        }
        if (password.chars().allMatch(Character::isDigit)) {
            throw BizException.badRequest(1036, "密码不能全是数字");
        }
        if (WEAK_PASSWORDS.contains(password.toLowerCase())) {
            throw BizException.badRequest(1036, "这个密码太常见了，换一个");
        }
        // 密码等于用户名，等于没设——而且它是最容易被猜到的组合
        String username = store.findUser(userId).map(UserView::username).orElse("");
        if (!username.isEmpty() && username.equalsIgnoreCase(password)) {
            throw BizException.badRequest(1036, "密码不能和用户名相同");
        }
    }

    private MeView me(long userId) {
        return store.findMe(userId)
                .orElseThrow(() -> BizException.unauthorized(2001, "登录已失效，请重新登录"));
    }
}
