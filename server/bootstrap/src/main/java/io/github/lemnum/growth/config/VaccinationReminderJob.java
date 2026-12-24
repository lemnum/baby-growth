package io.github.lemnum.growth.config;

import io.github.lemnum.growth.application.notification.VaccinationReminderNotifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 疫苗接种提醒的定时入口：每天早 8 点（东八区）扫明天要打的疫苗。
 *
 * <p>默认关闭（matchIfMissing=false）：没申请模板、没攒够订阅次数前不该天天报错/空跑。
 * 配好 {@code WECHAT_NOTIFY_MOCK=false} + {@code WECHAT_TMPL_VACCINATION_REMINDER}
 * 后用 {@code NOTIFY_VACCINATION_REMINDER_ENABLED=true} 打开。
 *
 * <p>cron 显式带 {@code zone}，不依赖容器时区（Docker 常为 UTC，直接写 8 点会变成北京时间 16 点）。
 */
@Component
@ConditionalOnProperty(name = "app.notification.vaccination-reminder.enabled",
        havingValue = "true", matchIfMissing = false)
public class VaccinationReminderJob {

    private static final Logger log = LoggerFactory.getLogger(VaccinationReminderJob.class);

    private final VaccinationReminderNotifier notifier;

    public VaccinationReminderJob(VaccinationReminderNotifier notifier) {
        this.notifier = notifier;
    }

    /** 异常必须在任务内吃掉，否则下一轮照跑但看不到用例自己的结果日志。 */
    @Scheduled(cron = "${app.notification.vaccination-reminder.cron:0 0 8 * * *}",
            zone = "${app.notification.vaccination-reminder.zone:Asia/Shanghai}")
    public void run() {
        try {
            int sent = notifier.run();
            log.info("疫苗接种提醒推送完成，发出 {} 条", sent);
        } catch (RuntimeException ex) {
            log.error("疫苗接种提醒推送异常终止，下一轮重试", ex);
        }
    }
}
