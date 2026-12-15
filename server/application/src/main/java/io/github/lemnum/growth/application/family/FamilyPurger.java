package io.github.lemnum.growth.application.family;

import io.github.lemnum.growth.application.port.FamilyDeletionStore;
import io.github.lemnum.growth.application.port.SystemConfigPort;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * 家庭删除的后台遍历（07 §7.2 d、02 §1 · S11 "遍历的幂等与断点"）。
 *
 * <p>二次确认只做三件事：把状态改成 {@code purging}、移出全部成员、撤销邀请。
 * 真正的数据遍历在这里，<b>分批、串行、可中断</b>：
 *
 * <ul>
 *   <li><b>分批</b>：一次 200 行。几千行的一个事务会卡死 SQLite 的其他写请求
 *       （单写者，{@code busy_timeout} 5 秒一到就报 {@code SQLITE_BUSY}），
 *       而且失败后回不到"什么都没做"——已经删了一半。</li>
 *   <li><b>串行</b>：一次只清一个家庭。并行的收益在多写者的库上才有，这里只有排队。</li>
 *   <li><b>可中断</b>：每步都是「把 {@code deleted_seq=0} 的改成 {@code id}」，天然幂等。
 *       进程中途挂了，重启后扫 {@code status='purging' AND deleted_seq=0} 接着跑，不重不漏。
 *       所以<b>不需要进度表</b>：状态本身就是进度。</li>
 * </ul>
 *
 * <p>为什么图片是"进回收站"而不是直接删盘：家庭删除是逻辑删除，图片还要留一段保留期。
 * 用户"手滑删了家庭"之后真的会来问，而磁盘清理只该有一个地方管——回收站任务。
 */
@Service
public class FamilyPurger {

    private static final Logger log = LoggerFactory.getLogger(FamilyPurger.class);

    private static final long DAY_MILLIS = 24 * 3600_000L;

    /** 系统操作人 id。{@code deleted_by} 是 {@code NOT NULL} 时才需要真值，这里用 0 表示"系统"。 */
    private static final long SYSTEM_OPERATOR = 0L;

    private static final String KEY_RETENTION_DAYS = "file_retention_days";
    private static final int DEFAULT_RETENTION_DAYS = 30;

    /**
     * 单个家庭一轮最多跑多少批（200 × 200 = 4 万条）。
     *
     * <p>不设上限的话，一个几十万条日记的家庭会把这一轮占满几个小时，
     * 后面排队的家庭全部延后——而它们本来只需要几秒。没清完的下一轮接着来。
     */
    private static final int MAX_ROUNDS_PER_FAMILY = 200;

    private final FamilyDeletionStore deletions;
    private final SystemConfigPort config;
    private final Clock clock;
    private final int batchSize;
    private final int maxFamiliesPerRun;
    private final long batchPauseMillis;

    public FamilyPurger(FamilyDeletionStore deletions, SystemConfigPort config, Clock clock,
                        @Value("${app.family.purge.batch-size:200}") int batchSize,
                        @Value("${app.family.purge.max-families:5}") int maxFamiliesPerRun,
                        @Value("${app.family.purge.batch-pause-ms:50}") long batchPauseMillis) {
        this.deletions = deletions;
        this.config = config;
        this.clock = clock;
        this.batchSize = Math.max(1, batchSize);
        this.maxFamiliesPerRun = Math.max(1, maxFamiliesPerRun);
        this.batchPauseMillis = Math.max(0, batchPauseMillis);
    }

    /** 跑一轮。返回本轮清完的家庭与残留的家庭，测试直接断言这两个数。 */
    public Result purge() {
        long now = clock.millis();
        List<Long> pending = deletions.findPendingPurge(maxFamiliesPerRun);
        List<Long> finished = new ArrayList<>();
        List<Long> unfinished = new ArrayList<>();

        for (long familyId : pending) {
            if (purgeOne(familyId, now)) {
                finished.add(familyId);
            } else {
                unfinished.add(familyId);
            }
        }

        Result result = new Result(pending.size(), List.copyOf(finished), List.copyOf(unfinished));
        if (!pending.isEmpty()) {
            // 有 purging 家庭时才打 info：正常情况下这条日志永远不出现
            log.info("家庭清理 {}", result);
        } else {
            log.debug("家庭清理 {}", result);
        }
        return result;
    }

    /**
     * 清一个家庭。返回 true 表示这一轮清完了（{@code family.deleted_seq} 已置位）。
     *
     * <p>循环条件用"这一轮有没有动到任何一行"，而不是"数一遍还剩多少"：
     * 前者是 4 条 UPDATE 的返回值，后者是 4 次 COUNT。两者都能收敛，前者便宜得多。
     */
    private boolean purgeOne(long familyId, long now) {
        long purgeAt = now + retentionDays() * DAY_MILLIS;

        for (int round = 0; round < MAX_ROUNDS_PER_FAMILY; round++) {
            int moved = deletions.purgeDiaries(familyId, batchSize, now, SYSTEM_OPERATOR);
            moved += deletions.purgeLikes(familyId, batchSize, now);
            moved += deletions.purgeComments(familyId, batchSize, now);
            moved += deletions.recycleAssets(familyId, batchSize, purgeAt, now);
            // 生长记录按孩子累积（一个孩子一生上百条），跟日记同档分批
            moved += deletions.purgeGrowthRecords(familyId, batchSize, now, SYSTEM_OPERATOR);
            // 小表一个家庭最多几十行，一轮就该归零
            moved += deletions.purgeSmallTables(familyId, now, SYSTEM_OPERATOR);

            if (moved == 0) {
                if (deletions.hasLeftover(familyId)) {
                    // 一行都没动却还有残留：说明有个查询和清理的条件对不上（比如某张表
                    // 少了 family_id）。留着家庭在 purging 状态，下一轮还会再来，日志能看见
                    log.warn("家庭清理无进展但有残留，检查清理条件是否覆盖全部表 familyId={}", familyId);
                    return false;
                }
                // 收尾。CAS 失败只可能是另一个实例在同时收尾，结果一样，不必报错
                if (!deletions.finish(familyId, SYSTEM_OPERATOR, now)) {
                    log.info("家庭已被其他实例收尾 familyId={}", familyId);
                }
                return true;
            }

            if (batchPauseMillis > 0) {
                // 让出写锁：连续几百条 UPDATE 会把用户请求一直排在看门狗后面
                try {
                    Thread.sleep(batchPauseMillis);
                } catch (InterruptedException ex) {
                    // 被中断说明进程要停了。中断标志要还原，剩下的下一轮接着清
                    Thread.currentThread().interrupt();
                    return false;
                }
            }
        }

        log.info("家庭清理达到单轮上限，剩余数据下一轮继续 familyId={} rounds={}",
                familyId, MAX_ROUNDS_PER_FAMILY);
        return false;
    }

    /** 图片进回收站后的保留天数：配置写坏不算失败，退回默认值。 */
    private int retentionDays() {
        String raw = config.value(KEY_RETENTION_DAYS);
        if (raw == null || raw.isBlank()) {
            return DEFAULT_RETENTION_DAYS;
        }
        try {
            return Math.max(1, Integer.parseInt(raw.trim()));
        } catch (NumberFormatException ex) {
            log.warn("配置 {} 不是整数：{}，使用默认值 {}", KEY_RETENTION_DAYS, raw, DEFAULT_RETENTION_DAYS);
            return DEFAULT_RETENTION_DAYS;
        }
    }

    /** 一轮的结果。{@code unfinished} 非空表示这一轮没清完，下一轮会接着扫到。 */
    public record Result(int scanned, List<Long> finished, List<Long> unfinished) {
    }
}
