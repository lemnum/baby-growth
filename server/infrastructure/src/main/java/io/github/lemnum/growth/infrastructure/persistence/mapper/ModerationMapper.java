package io.github.lemnum.growth.infrastructure.persistence.mapper;

import io.github.lemnum.growth.infrastructure.persistence.entity.ModerationRow;
import java.util.List;
import org.apache.ibatis.annotations.Param;

/**
 * 人工审核（审核工作台）专用 SQL。
 *
 * <p><b>为什么不在 DiaryMapper 里加</b>：这里的读是跨家庭的（审核员不属于这些家庭），
 * 与内容域"必须限定 family_id"的口径相反。放在同一个 Mapper 里，下一个人很可能顺手
 * 复用某条带 family_id 的语句，或者在内容域的语句里漏掉家庭条件——两类事故都很难在评审里看出来。
 *
 * <p>队列的三个不变式写在每条语句里（不是写在 Java 里）：
 * {@code deleted_seq = 0}、{@code status = 'normal'}、{@code manual_audit_status = 'none'}、
 * {@code audit_status &lt;&gt; 'pass'}。少任何一条，工作台里就会出现"已经处理过"或"机器已放行"的条目。
 */
public interface ModerationMapper {

    /** 待审列表。{@code machineStatus} 为空表示不按机器结论过滤（reject + auditing 都要）。 */
    List<ModerationRow> page(@Param("machineStatus") String machineStatus,
                             @Param("cursorTime") Long cursorTime,
                             @Param("cursorId") Long cursorId,
                             @Param("limit") int limit);

    long count(@Param("machineStatus") String machineStatus);

    /** 单条。查不到 = 不在待审列表里（已审 / 已删 / 机器已放行），调用方统一 404。 */
    ModerationRow find(@Param("diaryId") long diaryId);

    /**
     * 写下人工结论。CAS 在 {@code manual_audit_status = 'none'} 上：
     * 两个审核员同时点，只有一个能成功，另一个拿到 0 行 → 409。
     *
     * <p>同时要求 {@code audit_status &lt;&gt; 'pass'}：列表打开后机器可能刚好判了通过，
     * 这时这条已经不在队列里，不该再被人"驳回"掉。
     */
    int decide(@Param("diaryId") long diaryId,
               @Param("status") String status,
               @Param("auditorId") long auditorId,
               @Param("reason") String reason,
               @Param("now") long now);
}
