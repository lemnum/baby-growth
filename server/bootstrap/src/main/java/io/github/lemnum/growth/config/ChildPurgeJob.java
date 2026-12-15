package io.github.lemnum.growth.config;

import io.github.lemnum.growth.application.family.ChildPurger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 待删除宝宝的到期清理入口。
 *
 * <p>同样是一分钟一轮：申请时已经快照了到期时间，清理早晚几分钟不影响"撤销权"——
 * 到期前撤销永远有效，到期后才撤销会被 CAS 拒绝。用 fixedDelay 避免上一轮没跑完就叠一轮。
 *
 * <p>异常在任务内部吃掉，保证下一轮照常跑并留下可检索的日志。
 */
@Component
@ConditionalOnProperty(name = "app.child.purge.enabled", havingValue = "true", matchIfMissing = true)
public class ChildPurgeJob {

    private static final Logger log = LoggerFactory.getLogger(ChildPurgeJob.class);

    private final ChildPurger purger;

    public ChildPurgeJob(ChildPurger purger) {
        this.purger = purger;
    }

    @Scheduled(fixedDelayString = "${app.child.purge.interval-ms:60000}",
            initialDelayString = "${app.child.purge.initial-delay-ms:30000}")
    public void run() {
        try {
            purger.purge();
        } catch (RuntimeException ex) {
            log.error("宝宝到期清理任务异常终止，下一轮重试", ex);
        }
    }
}
