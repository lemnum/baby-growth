package io.github.lemnum.growth.infrastructure.persistence.mapper;

import io.github.lemnum.growth.application.model.Views.AdminAuditRow;
import java.util.List;
import org.apache.ibatis.annotations.Param;

/** {@code sys_admin_log} Mapper。只增不改：审计能被改就等于没有审计。 */
public interface AdminAuditMapper {

    int insert(@Param("operatorId") long operatorId, @Param("targetType") String targetType,
               @Param("targetId") Long targetId, @Param("action") String action,
               @Param("beforeJson") String beforeJson, @Param("afterJson") String afterJson,
               @Param("now") long now);

    /**
     * 按时间倒序。{@code operatorName} 走 LEFT JOIN：操作人被删了，日志也要留着，
     * 只是名字显示为空——把这行过滤掉等于篡改历史。
     */
    List<AdminAuditRow> list(@Param("offset") int offset, @Param("limit") int limit);

    long count();
}
