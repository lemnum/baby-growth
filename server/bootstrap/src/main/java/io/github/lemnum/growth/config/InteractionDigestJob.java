package io.github.lemnum.growth.config;

import io.github.lemnum.growth.application.notification.InteractionDigestNotifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 互动汇总的定时入口：只按点触发、兜住异常、打日志，判定都在用例里。
 *
 * <p>默认关闭（matchIfMissing=false）：没配模板 / 没开授权前，不该每天报错。
 * 配好 WECHAT_NOTIFY_MOCK=false + 模板 ID 后用
 * {@code app.notification.digest.enabled=true} 打开。
 */
@Component
@ConditionalOnProperty(name = "app.notification.digest.enabled", havingValue = "true", matchIfMissing = false)
public class InteractionDigestJob {

    private static final Logger log = LoggerFactory.getLogger(InteractionDigestJob.class);

    private final InteractionDigestNotifier notifier;

    public InteractionDigestJob(InteractionDigestNotifier notifier) {
        this.notifier = notifier;
    }

    /** 异常必须在任务内吃掉，否则下一轮照跑但看不到用例自己的结果日志。 */
    @Scheduled(cron = "${app.notification.digest.cron:0 0 20 * * *}")
    public void run() {
        try {
            int sent = notifier.run();
            log.info("互动汇总推送完成，发出 {} 条", sent);
        } catch (RuntimeException ex) {
            log.error("互动汇总推送异常终止，下一轮重试", ex);
        }
    }
}
