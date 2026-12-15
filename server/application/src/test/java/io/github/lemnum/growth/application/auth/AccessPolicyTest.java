package io.github.lemnum.growth.application.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.lemnum.growth.application.error.BizException;
import io.github.lemnum.growth.application.port.AccessStore;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 统一鉴权的判定顺序：超管 → 角色码 → 权限码 → 403/3021。
 *
 * <p>纯逻辑，不起容器。这几条分支值得单独钉住，因为它们决定的是"谁进得来"：
 * <ol>
 *   <li>超管短路：管理员的 {@code sys_role_permission} 少一行也不该被挡在门外；</li>
 *   <li>角色码命中：{@code require(userId, "ROLE_MEMBER")} 这类调用走的是角色而不是权限；</li>
 *   <li>权限码命中：审核员只有一个 {@code diary.audit.manual} 也能审；</li>
 *   <li>三条都不中 → {@code 403/3021}，<b>不是 3007</b>——后者是家庭域的码。</li>
 * </ol>
 *
 * <p>另一条容易被忽略的语义在 {@link AccessPolicy#context(long)}：请求里那份快照只对
 * "快照本人"有效。管理端会拿自己的上下文去判别人的能力（"这个人是不是管理员"），
 * 不校验 {@code userId} 一致就会把自己的超管身份套到别人头上——这条也在这里钉住。
 */
class AccessPolicyTest {

    private static final long ALICE = 1L;
    private static final long BOB = 2L;

    @Test
    @DisplayName("超管：什么 code 都放行，连库里没配的权限也放行")
    void superUserPassesEverything() {
        AccessPolicy policy = policy(
                new AccessContext(ALICE, true, Set.of("ROLE_ADMIN"), Set.of()));

        assertThat(policy.allows(ALICE, "user.disable")).isTrue();
        assertThat(policy.allows(ALICE, "diary.audit.manual")).isTrue();
        // 超管的定义就是"不需要逐条授权"：任何人给管理员补权限点都是白费力气
        assertThat(policy.allows(ALICE, "some.future.perm")).isTrue();
    }

    @Test
    @DisplayName("角色码命中即放行：familyQuota 那种按 ROLE_MEMBER 判的调用走这一支")
    void roleCodeMatchPasses() {
        AccessPolicy policy = policy(
                new AccessContext(ALICE, false, Set.of("ROLE_MEMBER"), Set.of("family.create")));

        assertThat(policy.allows(ALICE, "ROLE_MEMBER")).isTrue();
        assertThat(policy.allows(ALICE, "family.create")).isTrue();
        // 角色码与权限码在同一个入参位置上，调用方不需要知道自己是哪一种
        assertThat(policy.allows(ALICE, "ROLE_ADMIN")).isFalse();
        assertThat(policy.allows(ALICE, "user.view")).isFalse();
    }

    @Test
    @DisplayName("权限码命中即放行：审核员只有 diary.audit.manual 一个点，进不了管理端")
    void permCodeMatchPassesWithoutAdmin() {
        AccessPolicy policy = policy(
                new AccessContext(ALICE, false, Set.of("ROLE_AUDITOR"), Set.of("diary.audit.manual")));

        assertThat(policy.allows(ALICE, "diary.audit.manual")).isTrue();
        assertThat(policy.allows(ALICE, "admin.overview")).isFalse();
        assertThat(policy.allows(ALICE, "user.disable")).isFalse();
    }

    @Test
    @DisplayName("都不中抛 403/3021，不是家庭域的 3007")
    void mismatchThrowsSystemLevelCode() {
        AccessPolicy policy = policy(
                new AccessContext(ALICE, false, Set.of("ROLE_NORMAL"), Set.of("family.create")));

        assertThatThrownBy(() -> policy.require(ALICE, "user.view"))
                .isInstanceOf(BizException.class)
                .satisfies(e -> {
                    BizException biz = (BizException) e;
                    assertThat(biz.code()).isEqualTo(AccessPolicy.NO_PERMISSION);
                    assertThat(biz.code()).isEqualTo(3021);
                    assertThat(biz.httpStatus()).isEqualTo(403);
                    // message 带 code：403 在前端是静默的，排障只能靠日志这一句
                    assertThat(biz.getMessage()).contains("user.view");
                });
    }

    @Test
    @DisplayName("鉴权码写空是编程错误，不能静默放行也不能静默拒绝")
    void blankCodeIsProgrammingError() {
        AccessPolicy policy = policy(
                new AccessContext(ALICE, true, Set.of("ROLE_ADMIN"), Set.of()));

        assertThatThrownBy(() -> policy.allows(ALICE, " "))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> policy.allows(ALICE, null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("请求里的快照只对本人有效：判别人必须现查，否则超管身份会串到别人头上")
    void snapshotIsOnlyValidForItsOwner() {
        AccessContext aliceIsSuper = new AccessContext(ALICE, true, Set.of("ROLE_ADMIN"), Set.of());
        AccessContext bobIsNobody = new AccessContext(BOB, false, Set.of("ROLE_NORMAL"), Set.of());

        // 请求上下文里装的是 ALICE 的快照；此时要判 BOB 有没有 user.view
        AccessStore store = userId -> bobIsNobody;
        AccessPolicy policy = new AccessPolicy(store, new Holder(Optional.of(aliceIsSuper)));

        assertThat(policy.allows(BOB, "user.view")).isFalse();
        assertThat(policy.allows(ALICE, "user.view")).isTrue();
    }

    @Test
    @DisplayName("没有请求上下文（定时任务、后台线程）时回落到查库")
    void fallsBackToStoreWithoutRequest() {
        AccessContext loaded = new AccessContext(ALICE, false, Set.of("ROLE_NORMAL"), Set.of("user.view"));
        AccessPolicy policy = new AccessPolicy(userId -> loaded, new Holder(Optional.empty()));

        assertThat(policy.allows(ALICE, "user.view")).isTrue();
    }

    // ------------------------------------------------------------------ 假件

    private static AccessPolicy policy(AccessContext ctx) {
        return new AccessPolicy(userId -> ctx, new Holder(Optional.of(ctx)));
    }

    private record Holder(Optional<AccessContext> snapshot) implements AccessContextHolder {

        @Override
        public Optional<AccessContext> current() {
            return snapshot;
        }

        @Override
        public void attach(AccessContext context) {
            throw new UnsupportedOperationException("单测里不装载");
        }
    }
}
