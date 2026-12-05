package com.babygrowth.config;

import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

/**
 * 展示副本线程池：单线程串行，和审核池分开。
 *
 * <p><b>为什么单独一个池而不是复用审核池</b>：两者抢的都是 CPU 和 SQLite 写锁，
 * 但优先级完全相反。审核决定"别人能不能看见"，副本只决定"看得清不清"；
 * 挤在一个池里，一批缩略图会把一条待审的日记卡在看不见的状态。
 *
 * <p><b>为什么是 1 个线程</b>：ffmpeg 一个进程就能吃满一核，服务器只有 1.9G 内存、
 * 还要和 nginx / acme / frps 共存。串行是唯一能保证"转图时接口不会明显变慢"的做法；
 * 补生成任务本来就是后台慢慢追，不追求吞吐。
 *
 * <p><b>队列 200 + 丢弃</b>：队列满说明积压了几百张图，这时候再让上传请求等空位没有意义。
 * 丢掉的任务不会丢数据——它只是没有副本，读取侧回退到原图，下一轮补生成还会捞到它。
 */
@Configuration(proxyBeanMethods = false)
public class VariantExecutorConfig {

    @Bean("variantExecutor")
    public Executor variantExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(1);
        executor.setMaxPoolSize(1);
        executor.setQueueCapacity(200);
        executor.setThreadNamePrefix("variant-");
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(20);
        executor.setRejectedExecutionHandler((runnable, pool) -> {
            throw new RejectedExecutionException("副本队列已满（" + pool.getQueue().size() + " 条排队中）");
        });
        executor.initialize();
        return executor;
    }
}
