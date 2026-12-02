package com.babygrowth.application.port;

import com.babygrowth.application.model.Views.FileAssetView;
import com.babygrowth.application.model.Views.ImageRef;
import com.babygrowth.application.model.Views.OrphanAsset;
import java.util.List;
import java.util.Optional;

/**
 * 文件资产 + 日记图片的出站端口（{@code file_asset} / {@code diary_image}）。
 *
 * <p>「绑定」是这里唯一需要小心的方法：日记发布时把上传阶段留下的孤儿文件
 * 认领到这条日记名下，必须用 CAS 判影响行数，否则同一个 {@code file_id}
 * 能被两条日记同时引用，删掉一条就把另一条的图也回收了（07 §3.2 第 3 条）。
 */
public interface FileStore {

    /** 插入一条待绑定的文件资产（{@code biz_type}/{@code biz_id} 为空），返回主键。 */
    long insertAsset(long familyId, String path, String url, long size, String mime,
                     int width, int height, long uploaderId, long now);

    /**
     * 绑定到日记。
     *
     * <p>CAS 条件一次性覆盖四种失败：不存在、不是本家庭的、不是我上传的、已被别的日记抢走。
     * 返回 false 时调用方必须让整个事务回滚——半绑定的日记（image_count 与 diary_image 对不上）
     * 比"发布失败"难查得多。
     */
    boolean bindToDiary(long fileId, long diaryId, long familyId, long uploaderId);

    /** 查一条资产的当前状态（绑定后取宽高用）。 */
    Optional<FileAssetView> findAsset(long fileId);

    /** 写一条 {@code diary_image}（宽高从 {@code file_asset} 冗余过来，瀑布流免 join）。 */
    void insertDiaryImage(long diaryId, long fileId, int sortNo, int width, int height);

    /** 按 {@code sort_no} 升序取一条日记的图。 */
    List<ImageRef> listImages(long diaryId);

    // ------------------------------------------------------------------ 孤儿清理

    /**
     * 上传后超过 {@code cutoff} 仍未被任何业务认领的图，**最老的先返回**。
     *
     * <p>走 {@code ix_file_orphan (created_at) WHERE biz_id IS NULL AND status='normal'} 这条部分索引。
     * 按 {@code created_at} 升序是为了"一直清不完时，先清最老的"——反过来会让刚过期的
     * 永远排在后面，一直攒着。
     *
     * @param cutoff 早于此毫秒数视为过期（即 now - 保留期）
     * @param limit  单批上限。有积压时靠多轮消化，不靠一次扫描把库锁住
     */
    List<OrphanAsset> findOrphans(long cutoff, int limit);

    /**
     * 已被标 {@code recycled}、{@code recycled_at} 不早于 {@code since} 的孤儿。
     *
     * <p>用途只有一个：**补删盘**。上一轮可能 CAS 标记成功但删盘失败（磁盘满、进程被杀），
     * 这些行状态已回收、盘上却还躺着文件。窗口不无限回溯，是因为再老的残留重试也不会有
     * 不同结果，只值得人工看一眼。
     */
    List<OrphanAsset> findRecycledOrphans(long since, int limit);

    /**
     * 把一条孤儿标成 {@code recycled}。<b>CAS，必须判返回值</b>。
     *
     * <p>条件 {@code biz_id IS NULL AND status='normal'} 挡住的是这条竞态：
     * 扫描到候选（孤儿）→ 用户正好发布了日记把这张图绑走 → 清理任务再来删。
     * 判了影响行数就只会出现"少清理一次"，判漏了就是"删掉一张正在用的图"，
     * 前端表现为某条日记的图永久裂开，且没有任何接口能修。
     *
     * @return false 表示这张图在扫描之后被认领了（或已被别处回收），调用方<b>不许删盘</b>
     */
    boolean recycleOrphan(long fileId, long now);
}
