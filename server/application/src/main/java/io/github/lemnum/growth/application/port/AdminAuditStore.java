package io.github.lemnum.growth.application.port;

import io.github.lemnum.growth.application.model.Views.AdminAuditRow;
import java.util.List;

/**
 * 管理操作审计（{@code sys_admin_log}）读写端口。
 *
 * <p>审计写失败<b>不应该让业务操作失败</b>吗？——不应该，但这不等于可以忽略。
 * 正确做法是：审计与业务在同一个事务里写，写不进去就一起回滚。
 * 否则会出现"角色改了、日志没记"的静默缺口，而那正是审计存在的唯一理由。
 */
public interface AdminAuditStore {

    void log(long operatorId, String targetType, Long targetId, String action,
             String beforeJson, String afterJson, long now);

    List<AdminAuditRow> list(int offset, int limit);

    long count();
}
