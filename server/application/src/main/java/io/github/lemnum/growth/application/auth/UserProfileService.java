package io.github.lemnum.growth.application.auth;

import io.github.lemnum.growth.application.config.SensitiveWordGuard;
import io.github.lemnum.growth.application.error.BizException;
import io.github.lemnum.growth.application.model.Views.MeView;
import io.github.lemnum.growth.application.port.AuthStore;
import java.time.Clock;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 「我的」页：读自助资料、改用户名与昵称。
 *
 * <p><b>用户名为什么必须能看能改</b>：注册时用户名是自动生成的（{@code user_} + 8 位数字），
 * 而家庭邀请按用户名定向。看不到自己的用户名，用户既不知道念什么给家人，也没法改成一个好记的。
 * 这不是"锦上添花的个人页"，是邀请链路的必要一环。
 *
 * <p>只能改一次：用户名是别人用来找你的标识，允许无限次改等于让"按用户名邀请"变成猜谜。
 * 次数记在 {@code username_change_count}，CAS 在 SQL 里做，并发下也不会改两次。
 */
@Service
public class UserProfileService {

    private static final Logger log = LoggerFactory.getLogger(UserProfileService.class);

    /** 小写字母、数字、下划线，4–20 位。大写不允许：用户名是标识，大小写混排会让"找错人"。 */
    private static final Pattern USERNAME_PATTERN = Pattern.compile("^[a-z0-9_]{4,20}$");
    private static final int NICKNAME_MAX = 20;

    private final AuthStore store;
    private final SensitiveWordGuard sensitiveWords;
    private final Clock clock;

    public UserProfileService(AuthStore store, SensitiveWordGuard sensitiveWords, Clock clock) {
        this.store = store;
        this.sensitiveWords = sensitiveWords;
        this.clock = clock;
    }

    public MeView me(long userId) {
        return store.findMe(userId)
                .orElseThrow(() -> BizException.unauthorized(2001, "登录已失效，请重新登录"));
    }

    /**
     * 改资料。两个字段都可选：传了才改，{@code null} 表示"这次不动"。
     *
     * <p>用 PUT 但保留"字段缺失即不改"的语义，是因为前端两个入口（改用户名、改昵称）
     * 各自只提交自己那一项；要求整包提交会把"改昵称"变成"顺带把用户名也提交一遍"。
     */
    @Transactional
    public MeView update(long userId, String username, String nickname) {
        MeView current = me(userId);

        if (nickname != null) {
            String trimmed = nickname.trim();
            if (trimmed.isEmpty()) {
                throw BizException.badRequest(1033, "昵称不能为空");
            }
            if (trimmed.length() > NICKNAME_MAX) {
                throw BizException.badRequest(1033, "昵称最多 " + NICKNAME_MAX + " 个字");
            }
            // 与家庭名称共用词表与归一规则：昵称同样在日记/评论里公开展示
            sensitiveWords.check(trimmed, 1043, "昵称");
            store.updateNickname(userId, trimmed);
        }

        if (username != null) {
            String normalized = username.trim().toLowerCase();
            if (!USERNAME_PATTERN.matcher(normalized).matches()) {
                throw BizException.badRequest(1032, "用户名需 4–20 位，只能用小写字母、数字和下划线");
            }
            if (!normalized.equals(current.username()) && store.usernameExists(normalized)) {
                throw BizException.conflict(5012, "这个用户名已经被占用了");
            }
            if (!store.updateUsername(userId, normalized, clock.millis())) {
                throw BizException.forbidden(3016, "用户名只能修改一次");
            }
            log.info("用户名变更 userId={} {} -> {}", userId, current.username(), normalized);
        }

        return me(userId);
    }

    /**
     * 申请注销账号：只把账号置为 {@code disabled}，<b>不删任何数据</b>。
     *
     * <p>这是"能过审、能兑现承诺"的最小实现，不是完整的注销：
     * 隐私指引里承诺"注销后十五个工作日内清除数据"，真正删数据要等定时任务上线。
     * 现在记下 {@code disabled_at}，就是为了将来那个任务有起点可扫。
     *
     * <p><b>为什么不删内容</b>：日记、评论属于家庭而不属于账号。
     * 一个人注销就把共同回忆挖掉一块，是比"数据多留几天"更糟的后果。
     * 所以注销后他自己进不来（登录与所有接口都会拦），家人看到的日记仍然完整。
     *
     * <p><b>幂等</b>：重复提交返回成功，不报错。用户连点两次不该看到"操作失败"。
     */
    @Transactional
    public void deactivate(long userId) {
        MeView current = me(userId);
        if (!store.deactivateUser(userId, clock.millis())) {
            log.info("重复的注销申请，账号已是停用状态 userId={}", userId);
            return;
        }
        log.info("账号已注销（软停用）userId={} username={}", userId, current.username());
    }
}
