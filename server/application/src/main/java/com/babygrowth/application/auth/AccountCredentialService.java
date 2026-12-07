package com.babygrowth.application.auth;

import com.babygrowth.application.config.RuntimeEnv;
import com.babygrowth.application.error.BizException;
import com.babygrowth.application.model.Views.IdentityView;
import com.babygrowth.application.model.Views.MeView;
import com.babygrowth.application.model.Views.PasswordCredential;
import com.babygrowth.application.model.Views.UserView;
import com.babygrowth.application.port.AuthStore;
import com.babygrowth.application.port.PasswordHasher;
import com.babygrowth.application.port.WechatPort;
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
    private final Clock clock;
    private final String appid;

    public AccountCredentialService(AuthStore store,
                                    PasswordHasher hasher,
                                    WechatPort wechat,
                                    Clock clock,
                                    @Value("${app.wechat.appid:wx-local-dev}") String appid) {
        this.store = store;
        this.hasher = hasher;
        this.wechat = wechat;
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

    // ------------------------------------------------------------------ 内部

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
