package io.github.lemnum.growth.config;

import io.github.lemnum.growth.application.file.ImageVariantService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 补生成定时任务：把"还没有展示副本"的图一批一批交给 worker。
 *
 * <p><b>为什么需要它</b>：上传时虽然立刻排了任务，但队列会满、进程会重启、任务会被杀。
 * 没有这个兜底，那些图就永远是原图当缩略图用——不会报错，只会一直慢。
 *
 * <p><b>为什么不需要任务表</b>：待办就是 {@code thumb_path IS NULL}。服务起来后扫一遍，
 * 之前没做完的自然接着做；失败的靠 {@code variant_attempts} 上限自然退出重试。
 *
 * <p>启动后延迟一分钟开跑：让迁移、登录密钥这些真正影响可用性的初始化先完成，
 * 也避开重启瞬间 ffmpeg 和 JIT 抢 CPU。
 */
@Component
public class VariantBackfillJob {

    private static final Logger log = LoggerFactory.getLogger(VariantBackfillJob.class);

    private final ImageVariantService variants;

    public VariantBackfillJob(ImageVariantService variants) {
        this.variants = variants;
    }

    /**
     * 异常在任务内部吃掉：{@code @Scheduled} 遇到未捕获异常只记一条、下一轮照跑，
     * 但会绕过 service 自己的计数，日志里就只剩堆栈、看不出这轮追到哪。
     */
    @Scheduled(fixedDelayString = "${app.file.variant.backfill-interval-ms:300000}",
            initialDelayString = "${app.file.variant.backfill-initial-delay-ms:60000}")
    public void run() {
        try {
            int submitted = variants.backfill();
            if (submitted > 0) {
                log.info("补生成展示副本：本批投递 {} 张", submitted);
            }
        } catch (RuntimeException ex) {
            log.error("补生成任务异常终止，下一轮重试", ex);
        }
    }
}
