package io.github.lemnum.growth.application.admin;

import io.github.lemnum.growth.application.auth.AccessPolicy;
import io.github.lemnum.growth.application.model.Views.AdminAuditPage;
import io.github.lemnum.growth.application.port.AdminAuditStore;
import java.time.Clock;
import org.springframework.stereotype.Service;

/**
 * 管理操作审计。
 *
 * <p><b>写在业务事务内</b>（调用方 {@code @Transactional} 内调用它），不做异步、不做 try-catch 吞掉：
 * 一个"改了角色但没留痕"的系统，比没有审计更危险——它让人以为有据可查。
 *
 * <p>只提供"追加"和"按页读"，没有删改：审计行一旦能被编辑，它就不再是证据。
 */
@Service
public class AdminAuditService {

    /** target_type 取值。写成常量而不是到处写字面量，改一处就够。 */
    public static final String TARGET_USER = "user";
    public static final String TARGET_CONFIG = "config";
    public static final String TARGET_ROLE_TEMPLATE = "family_role_template";
    /** 人工审核的决策记录挂在日记上（11 号 §5）。 */
    public static final String TARGET_DIARY = "diary";

    private final AdminAuditStore store;
    private final AccessPolicy access;
    private final Clock clock;

    public AdminAuditService(AdminAuditStore store, AccessPolicy access, Clock clock) {
        this.store = store;
        this.access = access;
        this.clock = clock;
    }

    public void record(long operatorId, String targetType, Long targetId, String action,
                       String beforeJson, String afterJson) {
        store.log(operatorId, targetType, targetId, action, beforeJson, afterJson, clock.millis());
    }

    /**
     * 一页审计记录，按时间倒序。
     *
     * <p>{@code total} 单独数一次而不是取本页条数：前端要显示"共 N 条"，
     * 让它自己累加会在筛选/刷新后算错。
     */
    public AdminAuditPage page(long operatorId, int page, int pageSize) {
        access.require(operatorId, "admin.log.view");
        int p = Math.max(1, page);
        int size = Math.min(100, Math.max(1, pageSize));
        long total = store.count();
        return new AdminAuditPage(total, p, size, store.list((p - 1) * size, size));
    }
}
