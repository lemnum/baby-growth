package io.github.lemnum.growth.config;

import io.github.lemnum.growth.application.file.ImageVariantService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 临时目录清理：删掉做完但没被搬走、或者中途死掉留下的图。
 *
 * <p>临时区的文件只在「ffmpeg 写完 → 写库 → mv」这三步之间存在，正常情况下一两秒就消失。
 * 能留下来的只有一种：进程在第 2 步和第 3 步之间被杀。它的路径没进库，也没有任何任务
 * 会再来找它，不清就是纯占盘。
 *
 * <p>保留 1 小时而不是几分钟：给"正在跑的那一张"留足余量。按 mtime 判断而不是按文件名里的
 * 时间戳，是因为文件可能在写完之后还停留很久——mtime 才是"最后有人碰它"的时刻。
 */
@Component
public class VariantTempCleanupJob {

    private static final Logger log = LoggerFactory.getLogger(VariantTempCleanupJob.class);

    private final ImageVariantService variants;
    private final long retentionMillis;

    public VariantTempCleanupJob(ImageVariantService variants,
                                 @Value("${app.file.tmp-retention-minutes:60}") long retentionMinutes) {
        this.variants = variants;
        this.retentionMillis = Math.max(1, retentionMinutes) * 60 * 1000;
    }

    @Scheduled(cron = "${app.file.tmp-cleanup.cron:0 40 * * * *}")
    public void run() {
        try {
            int removed = variants.cleanTemp(retentionMillis);
            if (removed > 0) {
                log.info("清理临时目录：删除 {} 个残留文件", removed);
            }
        } catch (RuntimeException ex) {
            log.error("临时目录清理异常，下一轮重试", ex);
        }
    }
}
