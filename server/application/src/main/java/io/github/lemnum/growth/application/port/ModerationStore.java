package io.github.lemnum.growth.application.port;

import io.github.lemnum.growth.application.model.Views.ModerationItem;
import java.util.List;
import java.util.Optional;

/**
 * 人工审核的出站端口：跨家庭的待审查询 + 决策 CAS。
 *
 * <p>与 {@link DiaryStore} 分开，是因为两者的"可见性"前提相反：内容域的所有查询都必须
 * 限定 {@code family_id}（家庭成员只能看自己家），这里刻意不带家庭条件（审核员不属于任何一家）。
 * 合成一个端口，将来某次改动很容易把家庭条件带过来或漏掉。
 */
public interface ModerationStore {

    /**
     * 待审列表，按 {@code (post_time, id)} 倒序游标分页。
     *
     * @param machineStatus {@code reject} / {@code auditing} / {@code null}（两者都要）
     */
    List<ModerationItem> page(String machineStatus, Long cursorTime, Long cursorId, int limit);

    /** 同条件的总数，给页头"待处理 N 条"。 */
    long count(String machineStatus);

    /**
     * 单条待审日记。查不到返回空——已人工审过、已删、机器已放行都算查不到，
     * 用例层统一按 404 处理，不区分原因（区分了就等于确认"这条存在但你没权看"）。
     */
    Optional<ModerationItem> find(long diaryId);

    /**
     * 写下人工结论。CAS 在"还没被人工处理过"上。
     *
     * @return {@code false} 表示已被别人处理或已出队，调用方按 409 处理
     */
    boolean decide(long diaryId, String status, long auditorId, String reason, long now);
}
