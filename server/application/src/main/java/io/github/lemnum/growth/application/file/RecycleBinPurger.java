package io.github.lemnum.growth.application.file;

import io.github.lemnum.growth.application.model.Views.PurgeCandidate;
import io.github.lemnum.growth.application.port.FileStoragePort;
import io.github.lemnum.growth.application.port.FileStore;
import java.time.Clock;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * 回收站到期清理：日记删除满保留期后，把它的图真正从盘上删掉。
 *
 * <p>删除日记只是逻辑删除（{@code deleted_seq = id}），图片也只是标成 {@code recycled}。
 * 这一步才是不可逆的那一下，所以顺序比什么都重要：
 *
 * <ol>
 *   <li><b>先 CAS 认领</b>（{@code recycled → purged}），影响行数为 1 才动磁盘。
 *       「扫到候选 → 用户正好点恢复 → 清理动手」这条时序只有它能挡住：恢复会把状态改回
 *       {@code normal}，CAS 就影响 0 行。判漏了就是"恢复成功、图全裂"——用户看到一条
 *       好日记，点开一张图都没有，而且没有任何接口能修（07 §5.2 结尾）。</li>
 *   <li><b>再删盘</b>。</li>
 *   <li><b>删盘失败就退回 {@code recycled}</b>（{@link FileStore#revertPurged}）。
 *       07 §8 的原话是"不要让状态变成 purged 而文件还在"：那样记录说删了、磁盘在涨，
 *       而且没有任何地方会再回来处理它。退回去，下一轮还扫得到。</li>
 * </ol>
 *
 * <p>为什么不是"先删盘再改状态"：恢复请求可以在两步之间把状态改成 {@code normal}，
 * 而我们手里已经拿到"可以删"的结论，照样会删掉一张刚恢复的图。
 *
 * <p>不做整批事务，理由与 {@link OrphanFileCleaner} 一样：SQLite 只有一个写者，
 * 几百条 UPDATE 共用一个事务会让用户发日记排在后面。每条独立提交，剩下一半下一轮接着做。
 */
@Service
public class RecycleBinPurger {

    private static final Logger log = LoggerFactory.getLogger(RecycleBinPurger.class);

    private final FileStore files;
    private final FileStoragePort storage;
    private final Clock clock;
    private final int batchSize;

    public RecycleBinPurger(FileStore files, FileStoragePort storage, Clock clock,
                            @Value("${app.file.recycle-purge.batch-size:200}") int batchSize) {
        this.files = files;
        this.storage = storage;
        this.clock = clock;
        this.batchSize = Math.max(1, batchSize);
    }

    /**
     * 跑一轮。
     *
     * @return 本轮做了什么。测试直接断言这些数字，日志照它打一行
     */
    public Result purge() {
        long now = clock.millis();
        List<PurgeCandidate> candidates = files.findPurgeCandidates(now, batchSize);

        int purged = 0;
        int restored = 0;
        int failed = 0;
        for (PurgeCandidate candidate : candidates) {
            // CAS 失败 = 刚被恢复（或已被别处处理）。绝不能删盘
            if (!files.markPurged(candidate.id(), now)) {
                restored++;
                log.debug("回收站文件在清理前被恢复，跳过 fileId={}", candidate.id());
                continue;
            }
            try {
                // 副本先删、原图最后：副本只是可重建的衍生物，原图是"真相"
                for (String path : candidate.allPaths()) {
                    storage.delete(path);
                }
                purged++;
            } catch (RuntimeException ex) {
                failed++;
                // 退回 recycled：状态留在 purged 而文件还在，等于"记录说删了、磁盘还在涨"，
                // 而且再没有任何地方会回来处理它
                files.revertPurged(candidate.id());
                log.error("回收站文件删盘失败，退回 recycled 等下一轮 fileId={} path={}",
                        candidate.id(), candidate.path(), ex);
            }
        }

        Result result = new Result(candidates.size(), purged, restored, failed);
        if (result.purged() + result.failed() > 0) {
            log.info("回收站清理 {}", result);
        } else {
            log.debug("回收站清理 {}", result);
        }
        return result;
    }

    /** 一轮的结果。{@code restored} 是"扫描后被恢复"，不是失败。 */
    public record Result(int scanned, int purged, int restored, int failed) {
    }
}
