package io.github.lemnum.growth.config;

import io.github.lemnum.growth.application.file.RecycleBinPurger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 回收站到期清理的定时入口。
 *
 * <p>只做三件事：按点触发、兜住异常、打日志。判定与删盘都在 {@link RecycleBinPurger} 里，
 * 测试直接调用例，不用等时钟——这是这个类唯一的职责边界。
 *
 * <p><b>为什么是每天 03:00</b>：清理的对象是"删除满 30 天"的记录，早几小时晚几小时没有区别。
 * 03:00 是全天写入最低的时段，而这一步要短时间连续抢 SQLite 的写锁。
 * 与孤儿清理（每小时第 17 分）分开，避免两个任务在同一秒撞在一起。
 */
@Component
@ConditionalOnProperty(name = "app.file.recycle-purge.enabled", havingValue = "true", matchIfMissing = true)
public class RecycleBinPurgeJob {

    private static final Logger log = LoggerFactory.getLogger(RecycleBinPurgeJob.class);

    private final RecycleBinPurger purger;

    public RecycleBinPurgeJob(RecycleBinPurger purger) {
        this.purger = purger;
    }

    /**
     * 异常必须在任务内部吃掉：{@code @Scheduled} 遇到未捕获异常只记一条日志、下一轮照样跑，
     * 但会绕过用例自己的结果日志，留下一堆"不知道清理到哪一步"的堆栈。
     */
    @Scheduled(cron = "${app.file.recycle-purge.cron:0 0 3 * * *}")
    public void run() {
        try {
            purger.purge();
        } catch (RuntimeException ex) {
            log.error("回收站清理任务异常终止，下一轮重试", ex);
        }
    }
}
