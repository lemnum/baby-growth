package io.github.lemnum.growth.application.family;

import io.github.lemnum.growth.application.port.FamilyStore;
import io.github.lemnum.growth.application.port.FamilyStore.ChildPurgeCandidate;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * 待删除宝宝的到期清理。
 *
 * <p>申请删除只写一个状态，真正的"移出家庭"在这里做。每次扫一批到期的宝宝，
 * 逐条 CAS 清档案、绑定与称谓（都在 store 的同一事务里）：
 *
 * <ul>
 *   <li><b>可中断</b>：一条失败只跳过这一条，下一轮还会扫到；CAS 保证不会清两次。</li>
 *   <li><b>撤销优先</b>：创建者撤销与清理抢同一行时，谁先改到 {@code pending_delete_at} 谁赢。
 *       清理的 CAS 带 {@code purge_at <= now} 且状态未清，撤销先到就不会被误删。</li>
 *   <li><b>不迁怒内容</b>：日记不跟着删——申请时已经要求没有活跃日记，回收站里的内容
 *       仍按原保留期走自己的清理任务。</li>
 * </ul>
 */
@Service
public class ChildPurger {

    private static final Logger log = LoggerFactory.getLogger(ChildPurger.class);

    /** 系统操作人 id：{@code deleted_by} 要区分"用户删的"与"到期系统清的"。 */
    private static final long SYSTEM_OPERATOR = 0L;

    private final FamilyStore families;
    private final Clock clock;
    private final int batchSize;

    public ChildPurger(FamilyStore families, Clock clock,
                       @Value("${app.child.purge.batch-size:50}") int batchSize) {
        this.families = families;
        this.clock = clock;
        this.batchSize = Math.max(1, batchSize);
    }

    /** 跑一轮。返回本轮到期、清掉与跳过的 id，测试直接断言这三个列表。 */
    public Result purge() {
        long now = clock.millis();
        List<ChildPurgeCandidate> due = families.findChildDeleteDue(now, batchSize);
        List<Long> finished = new ArrayList<>();
        List<Long> skipped = new ArrayList<>();

        List<Long> dueIds = new ArrayList<>();
        for (ChildPurgeCandidate candidate : due) {
            dueIds.add(candidate.childId());
            if (families.purgePendingChild(candidate.familyId(), candidate.childId(),
                    SYSTEM_OPERATOR, now)) {
                finished.add(candidate.childId());
            } else {
                // 撤销与清理撞在同一刻：以创建者的决定为准，跳过
                skipped.add(candidate.childId());
            }
        }

        Result result = new Result(List.copyOf(dueIds), List.copyOf(finished), List.copyOf(skipped));
        if (!due.isEmpty()) {
            log.info("宝宝到期清理 {}", result);
        }
        return result;
    }

    /** 一轮的结果。{@code skipped} 非空通常是撤销与清理撞在同一刻，下一轮不会再扫到它。 */
    public record Result(List<Long> due, List<Long> finished, List<Long> skipped) {
    }
}
