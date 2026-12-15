package io.github.lemnum.growth.application.file;

import io.github.lemnum.growth.application.model.Views.OrphanAsset;
import io.github.lemnum.growth.application.port.FileStoragePort;
import io.github.lemnum.growth.application.port.FileStore;
import java.time.Clock;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * 孤儿图片清理：上传成功但一直没被任何日记认领的图，过了保留期就回收。
 *
 * <p><b>为什么需要它</b>：用户在发布页选完图又退出是高频操作（发到一半接电话、改主意、
 * 手滑返回），每选一次就落一次盘。没有清理，磁盘只增不减，而且这些图永远不会出现在
 * 任何人的界面上——是一笔纯亏损。
 *
 * <p><b>顺序不能反</b>：先 CAS 标记该行已回收，成功之后才删盘。
 * <ul>
 *   <li>先删盘再改状态 → 中间崩了就是「行说这张图正常、还挂在日记上，但文件没了」，
 *       详情页永久缺图，而且没有任何入口能修</li>
 *   <li>先改状态再删盘 → 中间崩了只是留下一个没人引用的文件，下一轮的补删盘能自己收掉</li>
 * </ul>
 * 所以失败的方向要选「少清理一次」，不能选「删掉不该删的」。
 *
 * <p><b>为什么不加 {@code @Transactional} 把一批包起来</b>：SQLite 只有一个写者，
 * 一次清理几百条如果共用一个事务，用户发日记就得排在这几百次 UPDATE 后面。
 * 每条独立提交，持锁时间以毫秒计。代价是"一批只做一半"是正常状态——本来也不会丢东西，
 * 剩下的下一轮还会被扫到。
 */
@Service
public class OrphanFileCleaner {

    private static final Logger log = LoggerFactory.getLogger(OrphanFileCleaner.class);

    /**
     * 补删盘的回溯窗口。
     *
     * <p>窗口内的每一轮都会对同一批行再调一次 {@code deleteIfExists}（文件已不在就直接返回），
     * 这是刻意的：不额外加"盘已删"标记列，就不用改表；而几次 stat 的开销远小于维护一个状态位的复杂度。
     * 24 小时是为了覆盖"服务停了几个小时"的情况，窗口太短会让停机期间的失败永远不会被重试。
     */
    private static final long RETRY_WINDOW_MILLIS = 24L * 60 * 60 * 1000;

    private final FileStore files;
    private final FileStoragePort storage;
    private final Clock clock;
    private final long retentionMillis;
    private final int batchSize;

    public OrphanFileCleaner(FileStore files, FileStoragePort storage, Clock clock,
                            @Value("${app.file.orphan-cleanup.retention-hours:24}") long retentionHours,
                            @Value("${app.file.orphan-cleanup.batch-size:200}") int batchSize) {
        this.files = files;
        this.storage = storage;
        this.clock = clock;
        this.retentionMillis = Math.max(1, retentionHours) * 60 * 60 * 1000;
        this.batchSize = Math.max(1, batchSize);
    }

    /**
     * 跑一轮。
     *
     * @return 本轮做了什么。测试直接断言这些数字，日志也照它打一行
     */
    public Result cleanup() {
        long now = clock.millis();

        // 补删盘先跑：先查候选，本轮刚回收的就不会被重复算进这一遍
        int retried = retryPendingDeletes(now);

        List<OrphanAsset> candidates = files.findOrphans(now - retentionMillis, batchSize);
        int recycled = 0;
        int claimed = 0;
        int failed = 0;
        for (OrphanAsset asset : candidates) {
            // CAS 失败说明扫描之后这张图被发布了（或已被别处回收）。绝不能删盘——
            // 这正是"用户传完图隔天又来发日记"和"清理任务同时跑"撞在一起的唯一保护
            if (!files.recycleOrphan(asset.id(), now)) {
                claimed++;
                log.debug("孤儿在清理前被认领，跳过 fileId={}", asset.id());
                continue;
            }
            // 这里不关心"文件是否真的在"：刚 CAS 成功的行文件本就该在，不在是更早的补偿删留下的，
            // 也算处理完了。只有抛异常才算失败
            try {
                // 原图 + 两档副本一起删。只删原图会留下两份永远没人引用、也不会被任何
                // 后续清理选中的文件——它们的路径只挂在这一行上，行一旦 purged 就再也查不到
                for (String path : asset.allPaths()) {
                    storage.delete(path);
                }
                recycled++;
            } catch (RuntimeException ex) {
                failed++;
                log.error("孤儿文件删盘失败，等下一轮补删 fileId={} path={}", asset.id(), asset.path(), ex);
            }
        }

        Result result = new Result(candidates.size(), recycled, claimed, failed, retried);
        if (result.recycled() + result.retried() > 0 || result.failed() > 0) {
            log.info("孤儿清理 {}", result);
        } else {
            log.debug("孤儿清理 {}", result);
        }
        return result;
    }

    /**
     * 上一轮标记成功但文件没删掉的，这轮再删一次。
     *
     * <p>没有"已删"标记列可查，所以窗口内的会被反复扫到。{@code delete} 对不存在的文件不抛异常，
     * 但会返回 false——靠这个返回值把"真的删掉了"和"早就没了"分开，否则每轮日志都会报
     * 一批没删任何东西的"处理量"，看起来像在反复干活。
     */
    private int retryPendingDeletes(long now) {
        List<OrphanAsset> pending = files.findRecycledOrphans(now - RETRY_WINDOW_MILLIS, batchSize);
        int deleted = 0;
        for (OrphanAsset asset : pending) {
            try {
                boolean any = false;
                for (String path : asset.allPaths()) {
                    if (storage.delete(path)) {
                        any = true;
                    }
                }
                if (any) {
                    deleted++;
                }
            } catch (RuntimeException ex) {
                log.error("孤儿文件补删盘失败，下一轮再试 fileId={} path={}", asset.id(), asset.path(), ex);
            }
        }
        return deleted;
    }

    /** 一轮的结果。{@code claimed} 是"扫描后被认领"，不是失败，是正常竞态。 */
    public record Result(int scanned, int recycled, int claimed, int failed, int retried) {
    }
}
