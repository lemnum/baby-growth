package io.github.lemnum.growth.config;

import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

/**
 * 审核线程池：单线程串行执行后台审核任务。
 *
 * <p><b>为什么是 1 个线程</b>：两件事都是串行的理由。
 * 一是 SQLite 只有一个写者（连接池也是 1），审核回来要写 {@code diary} 和 {@code file_asset}，
 * 并发回填只会和用户请求抢锁；二是审核本身是外部 HTTP 调用，多线程只能让我们发得更快，
 * 不能让审核更快出结果。串行还让"谁先审完"可预测，出问题时日志顺序就是执行顺序。
 *
 * <p><b>为什么队列只有 200</b>：正常每天几十条，200 是几天的量。队列的意义是吸收突发，
 * 不是当缓冲区无限堆积——堆到几千条时，用户看到的"审核中"会持续几十分钟，
 * 那和失败没区别，不如放弃这次审核（内容停在待审，只有作者自己看得见）。
 *
 * <p><b>为什么拒绝策略是丢弃而不是让调用方阻塞</b>：调用方是一次 HTTP 请求，
 * 在发布接口里阻塞等队列空位，等于把"审核慢"变成"发布慢"。丢掉的后果是这条内容
 * 停在待审——安全方向，且用户的内容已经落库，什么都没有丢。
 *
 * <p><b>关闭时等待未完成的任务</b>：{@code waitForTasksToCompleteOnShutdown} 让滚动重启
 * 不丢已经在跑的那一条。上限 30 秒是为了不让重启卡在某个审核服务超时上。
 */
@Configuration(proxyBeanMethods = false)
public class AuditExecutorConfig {

    @Bean("auditExecutor")
    public Executor auditExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(1);
        executor.setMaxPoolSize(1);
        executor.setQueueCapacity(200);
        executor.setThreadNamePrefix("audit-");
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(30);
        executor.setRejectedExecutionHandler((runnable, pool) -> {
            // 抛而不是静默丢弃：调用方（AuditDispatcher）需要知道"这次没排上"，
            // 好让它明确返回"保持待审"。静默吞掉会让日志显示"已提交"，实际什么都没发生
            throw new RejectedExecutionException("审核队列已满（" + pool.getQueue().size() + " 条排队中）");
        });
        executor.initialize();
        return executor;
    }
}
