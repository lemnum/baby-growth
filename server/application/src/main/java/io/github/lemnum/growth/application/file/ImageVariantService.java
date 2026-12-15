package io.github.lemnum.growth.application.file;

import io.github.lemnum.growth.application.model.Views.FileAssetView;
import io.github.lemnum.growth.application.port.FileStore;
import io.github.lemnum.growth.application.port.ImageVariantPort;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * 生成图片的展示副本（缩略图 / 预览图）。
 *
 * <p><b>为什么异步</b>：一张 2000px 的图转两档要 100–200ms，9 张就是 1.5 秒。这段延迟放在
 * 上传接口里，用户看到的是"每选一张都要转圈"；放在后台，用户发布完可能已经生成好了。
 *
 * <p><b>为什么不需要任务表</b>：待办状态就是 {@code thumb_path IS NULL}。服务重启、
 * 任务被杀死、队列被清空，都不会丢活——定时任务扫一批没副本的行接着做。
 *
 * <p><b>为什么失败要计数</b>：坏图会让 ffmpeg 每次都失败，而扫描每轮都会重新捞到它。
 * 不计数就是无限重试（CPU 黑洞），计数到上限就跳过（{@code variant_attempts}）。
 *
 * <p><b>写入顺序：先写库，再 mv。</b> mv 失败要把列清回 NULL —— 库里的路径必须永远
 * 指向真实文件，否则读取侧看到列非空就不会回退，用户看到一张裂图，而没有任何代码会去修。
 */
@Service
public class ImageVariantService {

    private static final Logger log = LoggerFactory.getLogger(ImageVariantService.class);

    private final FileStore files;
    private final ImageVariantPort variantPort;
    private final Executor executor;
    private final int maxAttempts;
    private final int batchSize;

    public ImageVariantService(FileStore files, ImageVariantPort variantPort,
                               @Qualifier("variantExecutor") Executor executor,
                               @Value("${app.image.max-attempts:3}") int maxAttempts,
                               @Value("${app.file.variant.batch-size:20}") int batchSize) {
        this.files = files;
        this.variantPort = variantPort;
        this.executor = executor;
        this.maxAttempts = Math.max(1, maxAttempts);
        this.batchSize = Math.max(1, batchSize);
    }

    /** 上传成功后调一次。队列满就算了，下一轮补生成会兜住。 */
    public void schedule(long fileId) {
        try {
            executor.execute(() -> generate(fileId));
        } catch (RejectedExecutionException ex) {
            log.debug("副本队列已满，等补生成任务 fileId={}", fileId);
        }
    }

    /**
     * 扫一批还没副本的图，逐个投进队列。
     *
     * @return 本批投出去的数量；返回 0 说明已经追平
     */
    public int backfill() {
        List<FileAssetView> candidates = files.findVariantCandidates(maxAttempts, batchSize);
        for (FileAssetView asset : candidates) {
            schedule(asset.id());
        }
        return candidates.size();
    }

    /**
     * 清掉临时区里的残留文件。交给定时任务调，不在这里自己排期。
     *
     * @return 删掉的文件数
     */
    public int cleanTemp(long olderThanMillis) {
        return variantPort.cleanTemp(olderThanMillis);
    }

    /**
     * 生成一张（同步执行）。测试直接调它，生产走 {@link #schedule}。
     *
     * @return 这次是否真的生成了（已存在、已回收、失败都是 false）
     */
    public boolean generate(long fileId) {
        FileAssetView asset = files.findAsset(fileId).orElse(null);
        if (asset == null || !"normal".equals(asset.status())) {
            return false;
        }
        if (asset.thumbPath() != null && asset.previewPath() != null) {
            return false;
        }

        ImageVariantPort.Derived derived;
        try {
            derived = variantPort.derive(asset.path());
        } catch (RuntimeException ex) {
            files.markVariantFailure(fileId, ex.getMessage());
            log.warn("生成展示副本失败 fileId={} path={}", fileId, asset.path(), ex);
            return false;
        }

        try {
            boolean claimed = files.markVariants(fileId,
                    derived.previewPath(), FileService.URL_PREFIX + derived.previewPath(),
                    derived.thumbPath(), FileService.URL_PREFIX + derived.thumbPath());
            if (!claimed) {
                // 取候选到现在这几秒里，它可能被回收了（孤儿清理）或已被另一个任务补上。
                // 给一张已回收的图写路径 = 把它从清理队列里摘出来，文件永远留在盘上
                variantPort.discard(derived);
                return false;
            }
        } catch (RuntimeException ex) {
            variantPort.discard(derived);
            files.markVariantFailure(fileId, ex.getMessage());
            log.warn("回填展示副本失败 fileId={}", fileId, ex);
            return false;
        }

        try {
            variantPort.adopt(derived);
            return true;
        } catch (RuntimeException ex) {
            // 库已经指向了新路径，但文件没搬过去 —— 必须把列清掉，让读取侧回退到原图
            files.clearVariants(fileId);
            files.markVariantFailure(fileId, ex.getMessage());
            variantPort.discard(derived);
            log.error("展示副本搬文件失败，已清空列 fileId={}", fileId, ex);
            return false;
        }
    }
}
