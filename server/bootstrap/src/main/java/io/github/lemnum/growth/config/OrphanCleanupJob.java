package io.github.lemnum.growth.config;

import io.github.lemnum.growth.application.file.OrphanFileCleaner;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 孤儿图片清理的定时入口。
 *
 * <p>只做三件事：按点触发、兜住异常、打日志。判定与删除都在 {@link OrphanFileCleaner} 里，
 * 这样"什么时候跑"和"跑的时候做什么"能分开测——测试直接调用例，不用等时钟。
 *
 * <p><b>为什么默认每小时</b>：孤儿是"用户放弃发布"留下的，早一小时晚一小时清掉没有区别；
 * 而清理本身要抢 SQLite 唯一的写锁。频率再高只会白占资源。
 *
 * <p><b>为什么错开整点</b>：整点是各类定时任务挤在一起的时候（备份、对账、报表）。
 * 这台机器上现在只有这一个任务，但错开是零成本的，等有第二个任务时就没必要再改了。
 */
@Component
@ConditionalOnProperty(name = "app.file.orphan-cleanup.enabled", havingValue = "true", matchIfMissing = true)
public class OrphanCleanupJob {

    private static final Logger log = LoggerFactory.getLogger(OrphanCleanupJob.class);

    private final OrphanFileCleaner cleaner;

    public OrphanCleanupJob(OrphanFileCleaner cleaner) {
        this.cleaner = cleaner;
    }

    /**
     * 异常必须在任务内部吃掉。
     *
     * <p>Spring 的 {@code @Scheduled} 遇到未捕获异常只记一条日志、下一次照样会跑，
     * 但异常会绕过 {@link OrphanFileCleaner} 自己的结果日志，留下一堆
     * "不知道清理进行到哪一步"的堆栈。这里兜住，至少保证每轮都有一条可读的结论。
     */
    @Scheduled(cron = "${app.file.orphan-cleanup.cron:0 17 * * * *}")
    public void run() {
        try {
            cleaner.cleanup();
        } catch (RuntimeException ex) {
            log.error("孤儿清理任务异常终止，下一轮重试", ex);
        }
    }
}
