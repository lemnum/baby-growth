package io.github.lemnum.growth.application.auth;

import io.github.lemnum.growth.application.error.BizException;
import io.github.lemnum.growth.application.port.AccessStore;
import org.springframework.stereotype.Service;

/**
 * 系统级鉴权的唯一入口。
 *
 * <p>调用方只写一件事：{@code accessPolicy.require(userId, "diary.audit.manual")}。
 * 传进去的 {@code code} 既可以是权限码（{@code user.view}），也可以是角色码
 * （{@code ROLE_MEMBER}）——判定顺序把两者都覆盖了，调用方不需要知道它是哪一种。
 *
 * <p>判定顺序（短路，顺序本身是语义）：
 * <ol>
 *   <li>{@code is_super}：超管放行。这是唯一看 {@code sys_role.is_super} 的地方；</li>
 *   <li>角色码命中：{@code sys_user_role} 里有这个角色；</li>
 *   <li>权限码命中：{@code sys_role_permission × sys_permission} 里有这个权限。</li>
 * </ol>
 * 三条都不中 → {@code 403/3021}。
 *
 * <p><b>为什么 3021 而不是沿用 3007</b>：3007 是家庭域"你不是创建者/作者本人"的判定，
 * 代码里有 30 多处；系统级 RBAC 失败是另一回事。混用之后，日志里看到 403 分不清
 * 是"家里没权限"还是"系统没权限"，排障只能去猜。
 *
 * <p>系统级没有 Spring Security 可用（离线构建，不引该依赖），本类就是它缺席的那层。
 * 家庭级权限（{@code family_role_permission}）仍是另一套，不经过这里——
 * 那是 per-family 的授权，与 {@code sys_*} 三表没有关系。
 */
@Service
public class AccessPolicy {

    /** 系统级无权限码。与家庭域的 3007 划清边界，见类注释。 */
    public static final int NO_PERMISSION = 3021;

    private final AccessStore store;
    private final AccessContextHolder holder;

    public AccessPolicy(AccessStore store, AccessContextHolder holder) {
        this.store = store;
        this.holder = holder;
    }

    /**
     * 不满足就抛 {@code 403/3021}。message 里带缺失的 code：
     * 前端按 HTTP 状态处理（403 静默），排障的人则能直接看出是哪个权限没给。
     */
    public void require(long userId, String code) {
        if (!allows(userId, code)) {
            throw BizException.forbidden(NO_PERMISSION, "无权限：" + code);
        }
    }

    public boolean allows(long userId, String code) {
        if (code == null || code.isBlank()) {
            // 编程错误而不是业务错误：鉴权码是常量，写空了说明调用点写错，不该静默放行或静默拒绝
            throw new IllegalArgumentException("鉴权码不能为空");
        }
        AccessContext ctx = context(userId);
        if (ctx.isSuper()) {
            return true;
        }
        if (ctx.roleCodes().contains(code)) {
            return true;
        }
        return ctx.permCodes().contains(code);
    }

    /**
     * 当前用户的鉴权快照。
     *
     * <p>优先用请求里已装载的那份，但要校验 {@code userId} 一致：管理端会出现
     * "拿自己的快照去判别人的能力"的调用（例如查某个用户是不是管理员），
     * 那种情况必须现查，否则会把自己的超管身份套到别人头上。
     */
    public AccessContext context(long userId) {
        return holder.current()
                .filter(ctx -> ctx.userId() == userId)
                .orElseGet(() -> store.load(userId));
    }
}
