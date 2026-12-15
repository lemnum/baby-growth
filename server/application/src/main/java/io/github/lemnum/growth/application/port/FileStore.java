package io.github.lemnum.growth.application.port;

import io.github.lemnum.growth.application.model.Views.FileAssetView;
import io.github.lemnum.growth.application.model.Views.ImageRef;
import io.github.lemnum.growth.application.model.Views.OrphanAsset;
import io.github.lemnum.growth.application.model.Views.PurgeCandidate;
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

    // ---------------------------------------------------------------- 展示副本

    /**
     * 回填两档展示副本（先写列、再 mv 的那一步）。
     *
     * <p>CAS 在"还没有副本"上：worker 从取候选到写库之间可能隔了几秒，这期间图可能
     * 已被回收，给一张已回收的图写路径等于把它从清理队列里摘出来。
     *
     * @return false 表示这张图已经不可写（被回收 / 已被别的任务补上），调用方丢弃临时文件
     */
    boolean markVariants(long fileId, String previewPath, String previewUrl,
                         String thumbPath, String thumbUrl);

    /** mv 失败时把列清回 NULL（库里的路径必须永远指向真实文件）。 */
    void clearVariants(long fileId);

    /** 生成失败：尝试次数 +1、记原因。次数到上限后扫描不再捞它。 */
    void markVariantFailure(long fileId, String error);

    /** 待补生成的图：还没有副本、且尝试次数没到上限。 */
    List<FileAssetView> findVariantCandidates(int maxAttempts, int limit);

    /** 写一条 {@code diary_image}（宽高从 {@code file_asset} 冗余过来，瀑布流免 join）。 */
    void insertDiaryImage(long diaryId, long fileId, int sortNo, int width, int height);

    /** 按 {@code sort_no} 升序取一条日记的图。 */
    List<ImageRef> listImages(long diaryId);

    /**
     * 删掉这条日记的全部 {@code diary_image} 行（编辑换图的"整组重写"第一步）。
     *
     * <p>{@code file_asset} 一行都不动：留下的图仍然绑在这条日记上，只是位置行要重排。
     * 重排必须整组删了再写——{@code (diary_id, sort_no)} 是唯一索引，
     * 两张图交换位置时逐张改序号必然撞键。
     */
    void clearDiaryImages(long diaryId);

    /**
     * 把一张图从日记上解绑（换图时被移走的那些）。
     *
     * <p>解绑后它回到"上传了但没被认领"的状态，由孤儿清理按普通未认领文件收走——
     * 不解绑就会变成一份既不挂在任何日记上、也不会被孤儿清理选中的文件，永久占着磁盘。
     *
     * @return false 表示这张图已经不在这条日记上（并发编辑抢先了），调用方不必报错
     */
    boolean detachFromDiary(long diaryId, long fileId);

    /**
     * 回填单张图的审核结论。
     *
     * <p>结论挂在 {@code file_asset} 而不是 {@code diary_image} 上：审核的是这张图本身，
     * 与它最终挂在哪条日记无关——同一张图被换绑（编辑换图）时，已经审过的结果不该作废。
     * CAS 在 {@code audit_status='auditing'} 上，图被回收后迟到的结果改不动，这是对的。
     */
    void markImageAudit(long fileId, String status, String reason);

    // ------------------------------------------------------------------ 孤儿清理

    /**
     * 上传后超过 {@code cutoff} 仍未被任何业务认领的图，**最老的先返回**。
     *
     * <p>直接引用（宝宝头像/背景、家庭封面、用户头像）也算认领：它们存的是 file_id，
     * 没有 biz_id，但清理时同样要跳过，否则用户在档案页刚存上的图第二天就没了。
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

    // ------------------------------------------------------------------ 回收站

    /**
     * 日记删除时，把它的图一起移进回收站：{@code normal → recycled}，并写入统一的到期时刻。
     *
     * <p>{@code purgeAt} 与日记那一行的 {@code purge_at} 必须是<b>同一个值</b>。
     * 两边各算一次，会出现"日记还能恢复、图已经过期被删"——用户恢复出来一条图全裂的记录。
     *
     * @return 受影响的图片数（只用于日志；为 0 是正常情况：纯文字日记）
     */
    int recycleForDiary(long diaryId, long purgeAt, long now, Long deletedByUserId);

    /**
     * 恢复日记时把图从 {@code recycled} 拉回 {@code normal}，清空两个时间戳。
     *
     * <p>已经是 {@code purged} 的不会被动：文件早就不在了，改状态只会让前端拿到一个 404 的地址。
     * 这类图由调用方按 {@code sort_no} 报给前端留灰格。
     *
     * @return 恢复的图片数
     */
    int restoreForDiary(long diaryId);

    /**
     * 这条日记里**已经被物理清理**的图片序号（{@code purge_at} 到期、文件已删）。
     *
     * <p>返回的是 {@code sort_no} 而不是图片行本身：前端要按位置留灰格，
     * **不能重排**——重排会让用户以为图被换过（07 §5.3）。
     */
    List<Integer> findPurgedSortNos(long diaryId);

    /**
     * 把整个家庭里**还在回收站**的图立即到期（清空回收站）。
     *
     * <p>与 {@link #recycleForDiary} 是同一列上的两种写法：一个把 {@code purge_at} 推到
     * 30 天后，一个把它拉到此刻。只动 {@code status='recycled'} 的行——
     * {@code normal} 的图属于活着的日记，不能被一次"清空回收站"牵连。
     *
     * @return 受影响的图片数
     */
    int expireRecycledOfFamily(long familyId, long now);

    // ------------------------------------------------------- 回收站到期物理清理

    /**
     * 到期可清理的文件：{@code status='recycled' AND purge_at <= now}。
     *
     * <p>孤儿清理也会把行标成 {@code recycled}，但那些行的 {@code purge_at} 是 NULL
     * （它们在标回收的同一步就把盘上文件删了），所以不会被这里选中。
     */
    List<PurgeCandidate> findPurgeCandidates(long now, int limit);

    /**
     * 认领一个待清理的文件：{@code recycled → purged}。<b>CAS，必须判返回值，再决定删不删盘</b>。
     *
     * <p>这一步挡的是「清理扫到候选 → 用户点恢复 → 清理动手」：恢复会把状态改回
     * {@code normal}，于是这里的 CAS 影响 0 行，文件就该留着。判漏了就是
     * "恢复成功、图全裂"——用户看到一条好日记，点开一张图都没有，且没有任何接口能修。
     *
     * @return false 表示刚被恢复（或已被别处清理），调用方<b>不许删盘</b>
     */
    boolean markPurged(long fileId, long now);

    /**
     * 删盘失败时把状态退回 {@code recycled}，让下一轮重试。
     *
     * <p>为什么不是"先删盘再改状态"：那样恢复请求可以在这两步之间把状态改成 normal，
     * 而我们手里已经拿到"可以删"的结论，照样会删掉一张刚恢复的图。
     * 先认领再删盘，出问题的只剩"认领了但盘没删掉"，而这个状态是可以退回去的。
     */
    boolean revertPurged(long fileId);
}
