package io.github.lemnum.growth.application.audit;

import io.github.lemnum.growth.application.config.RuntimeEnv;
import io.github.lemnum.growth.application.model.Views.IdentityView;
import io.github.lemnum.growth.application.port.AuthStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 把内部 {@code userId} 翻成微信 {@code openid}，给审核用。
 *
 * <h2>为什么审核要 openid</h2>
 * 微信 {@code security.msgSecCheck} v2 的 {@code openid} 是<b>必填</b>，官方要求
 * "用户需在近两小时访问过小程序"。它不是为了标识用户，而是让微信用"这个人的历史行为"
 * 做风控——同一条文本，长期正常用户和刚注册的号，判定阈值不一样。
 * 所以这不是"顺手带上"的元数据，是接口语义的一部分。
 *
 * <h2>为什么从 sys_user_identity 取而不是加一列</h2>
 * 登录时已经把 openid 存进 {@code sys_user_identity}（provider={@code miniapp}，
 * identifier={@code appid_openid}），这里把前缀切掉即可。再加一列意味着两处真相，
 * 迟早对不上。
 *
 * <h2>取不到时返回 null，不抛异常</h2>
 * 手机号注册、后台建的账号没有 {@code miniapp} 身份。这不是错误，是正常状态：
 * 审核实现自己决定降级方式（微信只能落"待审"，不能当通过——没有 openid 的调用会被
 * 接口直接拒，把"被拒"翻译成"通过"就等于审核从来没生效）。
 */
@Component
public class AuditSubjectResolver {

    private static final Logger log = LoggerFactory.getLogger(AuditSubjectResolver.class);

    private final AuthStore authStore;
    private final String identifierPrefix;

    public AuditSubjectResolver(AuthStore authStore,
                                @Value("${app.wechat.appid:wx-local-dev}") String appid) {
        this.authStore = authStore;
        // identifier 是 appid + "_" + openid，前缀必须以配置的 appid 为准：
        // 换过 appid 的账号（迁移/多小程序）前缀不同，硬编码切 "_" 后面那段会切错。
        // native 下 @Value 会固化，这里从 env 取，避免线上 appid 与写 token 时的 appid 不一致。
        this.identifierPrefix = RuntimeEnv.orEnv(appid, "WECHAT_APPID") + "_";
    }

    /** @return openid；该用户没有小程序身份时返回 null */
    public String openidOf(long userId) {
        String identifier = authStore.findIdentity(userId, "miniapp")
                .map(IdentityView::identifier)
                .orElse(null);
        if (identifier == null) {
            return null;
        }
        if (!identifier.startsWith(identifierPrefix)) {
            // 不是当前 appid 的身份：别的渠道来的用户。审核方拿不到它会降级，日志留个线索
            log.debug("用户的 miniapp 身份不属于当前 appid，审核不带 openid userId={}", userId);
            return null;
        }
        String openid = identifier.substring(identifierPrefix.length());
        return openid.isBlank() ? null : openid;
    }
}
