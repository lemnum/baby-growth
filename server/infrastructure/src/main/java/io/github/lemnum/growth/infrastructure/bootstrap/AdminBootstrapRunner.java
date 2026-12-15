package io.github.lemnum.growth.infrastructure.bootstrap;

import io.github.lemnum.growth.application.port.AuthStore;
import io.github.lemnum.growth.application.port.PasswordHasher;
import java.security.SecureRandom;
import java.time.Clock;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/**
 * 首个管理员自举：建号 + 随机密码打到控制台。
 *
 * <p><b>为什么是密码而不是激活码</b>：激活码只能在小程序里用（要靠 {@code wx.login} 的票据），
 * 而管理端将来要跑在 Web 上。密码是唯一一种"哪个端都能输"的凭证。
 *
 * <p><b>为什么随机而不是固定</b>：固定密码意味着"没改过密码的部署"等于没有密码，
 * 而部署者往往不会改。随机密码只在首次启动的日志里出现一次，看完就得存下来。
 *
 * <p>三种情况，按顺序判断：
 * <ol>
 *   <li>有管理员但没密码（老版本用激活码建的）→ 补一个随机密码。不补的话他一重启就登不进来</li>
 *   <li>已有管理员且有密码 → 什么都不做。每次重启都打一个新密码，等于日志翻一遍就有一堆有效密码</li>
 *   <li>一个管理员都没有 → 建 {@code admin} + 随机密码 + ROLE_ADMIN</li>
 * </ol>
 *
 * <p><b>日志里出现明文密码是有意的，也有代价</b>：能读到日志的人就能登进来。
 * 所以生产环境要把日志文件权限收紧（部署文档里写了），并且首次登录后立刻改密 + 绑微信。
 */
@Component
public class AdminBootstrapRunner implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(AdminBootstrapRunner.class);

    private static final String ROLE_ADMIN = "ROLE_ADMIN";
    private static final String BASE_USERNAME = "admin";

    /**
     * 密码字符集：去掉 {@code 0O1ILl} 这些"抄错一个字符就登不进"的。
     * 密码是要人从日志里手抄到另一个设备的，可抄性比熵更重要——16 位 × 57 个字符仍然远超需要。
     */
    private static final String PASSWORD_CHARSET =
            "ABCDEFGHJKMNPQRSTUVWXYZabcdefghijkmnpqrstuvwxyz23456789";
    private static final int PASSWORD_LENGTH = 16;

    private final AuthStore store;
    private final PasswordHasher hasher;
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();

    public AdminBootstrapRunner(AuthStore store, PasswordHasher hasher, Clock clock) {
        this.store = store;
        this.hasher = hasher;
        this.clock = clock;
    }

    @Override
    public void run(ApplicationArguments args) {
        long now = clock.millis();

        // 1. 老管理员补密码：这是升级路径，不是正常路径
        Optional<Long> legacyAdmin = store.findAdminLackingPassword(ROLE_ADMIN);
        if (legacyAdmin.isPresent()) {
            String password = randomPassword();
            store.setPassword(legacyAdmin.get(), hasher.hash(password), now);
            printCredentials("已为现有管理员补设密码", "（账号 id " + legacyAdmin.get() + "）", password);
            return;
        }

        // 2. 已经有管理员了，什么都不做
        if (store.anyUserWithRole(ROLE_ADMIN)) {
            return;
        }

        // 3. 全新部署：建第一个管理员
        long roleId = store.findRoleId(ROLE_ADMIN)
                .orElseThrow(() -> new IllegalStateException("缺少系统角色 ROLE_ADMIN，迁移未执行？"));
        String username = nextAdminUsername();
        long userId = store.createUser(username, "active", "admin", now);
        String password = randomPassword();
        store.setPassword(userId, hasher.hash(password), now);
        store.assignRole(userId, roleId, now);
        printCredentials("已创建管理员账号", username, password);
    }

    /** {@code admin} 被占了就 {@code admin2}、{@code admin3}……用户名唯一索引是硬约束，不能硬写 admin。 */
    private String nextAdminUsername() {
        if (!store.usernameExists(BASE_USERNAME)) {
            return BASE_USERNAME;
        }
        for (int i = 2; i < 100; i++) {
            String candidate = BASE_USERNAME + i;
            if (!store.usernameExists(candidate)) {
                return candidate;
            }
        }
        throw new IllegalStateException("admin 用户名连续 99 个都被占用，请人工清理 sys_user");
    }

    private String randomPassword() {
        StringBuilder sb = new StringBuilder(PASSWORD_LENGTH);
        for (int i = 0; i < PASSWORD_LENGTH; i++) {
            sb.append(PASSWORD_CHARSET.charAt(random.nextInt(PASSWORD_CHARSET.length())));
        }
        return sb.toString();
    }

    private void printCredentials(String headline, String username, String password) {
        log.info("""

                ============================================================
                 {}
                   用户名：{}
                   密码：  {}
                 密码只在这里出现一次，请立刻保存。
                 登录后请：① 绑定微信（之后免密登录）② 修改密码
                ============================================================
                """, headline, username, password);
    }
}
