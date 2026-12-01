package com.babygrowth.infrastructure.bootstrap;

import com.babygrowth.application.port.AuthStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * 首个管理员自举。
 *
 * <p>不能把管理员手机号写进迁移脚本——那会进版本库。规则是：
 * 启动时若"active 的 ROLE_ADMIN 用户数 = 0"，读环境变量 {@code BOOTSTRAP_ADMIN_PHONE}
 * 建一个 {@code pending} 用户 + phone 凭证 + ROLE_ADMIN；该手机号首次验证码登录即激活。
 *
 * <p>这样"至少有一个管理员"从第一次启动就成立，也不需要人工跑 SQL（08 §8.5）。
 */
@Component
public class AdminBootstrapRunner implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(AdminBootstrapRunner.class);
    private static final String ROLE_ADMIN = "ROLE_ADMIN";

    private final AuthStore store;
    private final String bootstrapPhone;

    public AdminBootstrapRunner(AuthStore store,
                                @Value("${BOOTSTRAP_ADMIN_PHONE:}") String bootstrapPhone) {
        this.store = store;
        this.bootstrapPhone = bootstrapPhone;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        if (store.anyUserWithRole(ROLE_ADMIN)) {
            return;
        }
        if (bootstrapPhone == null || !bootstrapPhone.matches("^1[3-9]\\d{9}$")) {
            log.warn("当前没有任何管理员账号，且未配置 BOOTSTRAP_ADMIN_PHONE，管理员专区将无人可进");
            return;
        }
        if (store.findIdentity("phone", bootstrapPhone).isPresent()) {
            log.warn("BOOTSTRAP_ADMIN_PHONE 已存在账号，跳过自举");
            return;
        }
        long now = System.currentTimeMillis();
        long userId = store.createUser("admin_" + bootstrapPhone.substring(bootstrapPhone.length() - 4),
                "pending", "admin", now);
        store.addIdentity(userId, "phone", bootstrapPhone, true, now);
        long roleId = store.findRoleId(ROLE_ADMIN)
                .orElseThrow(() -> new IllegalStateException("缺少 ROLE_ADMIN，迁移未执行？"));
        store.assignRole(userId, roleId, now);
        log.info("已创建首个管理员账号（pending），手机号 {} 首次验证码登录后激活", bootstrapPhone);
    }
}
