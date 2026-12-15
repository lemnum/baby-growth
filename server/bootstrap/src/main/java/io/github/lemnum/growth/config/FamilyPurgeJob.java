package io.github.lemnum.growth.config;

import io.github.lemnum.growth.application.family.FamilyPurger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 家庭删除后台遍历的定时入口。
 *
 * <p><b>为什么是"每分钟一轮"而不是像回收站那样每天 03:00</b>：回收站清的是"删除满 30 天"的记录，
 * 早几小时没人在乎；而这里用户刚点了"确认永久删除"，之后每一次访问都是 404——
 * 数据却还躺在库里，从"确认"到"真的没了"隔一天，中间出问题都没人知道。
 * 每分钟扫一次，正常情况下一分钟内清完。
 *
 * <p>用 {@code fixedDelay} 而不是 {@code cron}：两轮之间隔一分钟，而不是"整分钟那一秒"。
 * 上一轮没清完（数据多）时不会因为撞上整点再叠一轮进来。
 *
 * <p>启动时晚 30 秒再跑第一轮：开机那几秒数据库连接池还在预热，
 * 这时候抢写锁会让健康检查超时，看起来像"服务起不来"。
 */
@Component
@ConditionalOnProperty(name = "app.family.purge.enabled", havingValue = "true", matchIfMissing = true)
public class FamilyPurgeJob {

    private static final Logger log = LoggerFactory.getLogger(FamilyPurgeJob.class);

    private final FamilyPurger purger;

    public FamilyPurgeJob(FamilyPurger purger) {
        this.purger = purger;
    }

    /**
     * 异常必须在任务内部吃掉：{@code @Scheduled} 遇到未捕获异常只记一条日志、下一轮照样跑，
     * 但会绕过用例自己的结果日志，留下一堆"不知道清到哪一步"的堆栈。
     */
    @Scheduled(fixedDelayString = "${app.family.purge.interval-ms:60000}",
            initialDelayString = "${app.family.purge.initial-delay-ms:30000}")
    public void run() {
        try {
            purger.purge();
        } catch (RuntimeException ex) {
            log.error("家庭清理任务异常终止，下一轮重试", ex);
        }
    }
}
