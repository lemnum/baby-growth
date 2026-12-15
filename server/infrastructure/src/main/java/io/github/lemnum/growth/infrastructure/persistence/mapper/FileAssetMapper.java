package io.github.lemnum.growth.infrastructure.persistence.mapper;

import io.github.lemnum.growth.application.model.Views.FileAssetView;
import io.github.lemnum.growth.application.model.Views.ImageRef;
import io.github.lemnum.growth.application.model.Views.OrphanAsset;
import io.github.lemnum.growth.application.model.Views.PurgeCandidate;
import io.github.lemnum.growth.infrastructure.persistence.entity.FileAsset;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import java.util.List;
import org.apache.ibatis.annotations.Param;

/**
 * {@code file_asset} 与 {@code diary_image} 的 Mapper。
 *
 * <p>两张表放一个 Mapper：{@code diary_image} 没有独立生命周期（08 §0.2），
 * 它的每一次写入都紧跟着一次 {@code file_asset} 的读或改，拆成两个 Mapper 只会让
 * "先绑后写"这个顺序散落在两个文件里。
 */
public interface FileAssetMapper extends BaseMapper<FileAsset> {

    /**
     * 绑定到日记。<b>必须判影响行数</b>。
     *
     * <p>四个条件缺一不可：存在、未被认领、属于本家庭、是我上传的。
     * 只写 {@code WHERE id=?} 就能让一张图被两条日记引用，删一条时把另一条的图回收掉。
     */
    int bindToDiary(@Param("fileId") long fileId,
                    @Param("diaryId") long diaryId,
                    @Param("familyId") long familyId,
                    @Param("uploaderId") long uploaderId);

    FileAssetView findAsset(@Param("fileId") long fileId);

    int insertDiaryImage(@Param("diaryId") long diaryId,
                         @Param("fileId") long fileId,
                         @Param("sortNo") int sortNo,
                         @Param("width") int width,
                         @Param("height") int height);

    /** 按 sort_no 升序：顺序是用户选图的顺序，不能按 id 排（同一秒内插入会乱）。 */
    List<ImageRef> listImages(@Param("diaryId") long diaryId);

    /**
     * 删掉这条日记的全部图片行（编辑换图时整组重写的第一步）。
     *
     * <p>为什么不逐张改 {@code sort_no}：唯一索引是 {@code (diary_id, sort_no)}，
     * 两张图交换位置时前一条 UPDATE 就撞键了。整组重写只有一种顺序，没有中间态。
     */
    int clearDiaryImages(@Param("diaryId") long diaryId);

    /**
     * 把一张图从日记上解绑（换图时被移走的那些）：{@code biz_id} 置空。
     *
     * <p>解绑之后它就回到"上传了但没被任何日记认领"的状态，由孤儿清理按普通未认领文件收走。
     * 不解绑的话它既不挂在任何日记上、也不会被孤儿清理选中——一份永远占着磁盘又没人看得见的文件。
     */
    int detachFromDiary(@Param("diaryId") long diaryId, @Param("fileId") long fileId);

    /**
     * 回填单张图的审核结论（CAS 在 {@code audit_status='auditing'}）。
     *
     * <p>判影响行数不是为了报错：审核期间用户可能删了这条日记、图被回收，
     * 迟到的结果改不动任何行才是正常结局。
     */
    int markImageAudit(@Param("fileId") long fileId,
                       @Param("status") String status,
                       @Param("reason") String reason);

    // ------------------------------------------------------------------ 展示副本

    /**
     * 回填两档展示副本的路径与 URL。<b>CAS 在"还没有副本"上</b>。
     *
     * <p>为什么需要 CAS：worker 取到候选、ffmpeg 转完、写库之前，这张图可能已经被回收
     * （{@code recycled}/{@code purged}）；给一张已经删掉的图写副本路径，等于把它从
     * 清理队列里摘出来，文件永远留在盘上。
     *
     * @return 0 表示这张图已经不可写（被回收、或已被另一个任务补上）
     */
    int markVariants(@Param("fileId") long fileId,
                     @Param("previewPath") String previewPath,
                     @Param("previewUrl") String previewUrl,
                     @Param("thumbPath") String thumbPath,
                     @Param("thumbUrl") String thumbUrl);

    /**
     * mv 失败时把列清回 NULL。
     *
     * <p>库里的路径必须永远指向一个真实文件：读取侧只按"列是否为空"决定回退，
     * 列非空但文件不在，用户看到的是裂图，而没有任何代码会去修它。
     */
    int clearVariants(@Param("fileId") long fileId);

    /** 生成失败：次数 +1 并记下原因，扫描按 {@code variant_attempts} 上限跳过死图。 */
    int markVariantFailure(@Param("fileId") long fileId, @Param("error") String error);

    /**
     * 待补生成的图：还没有副本、且尝试次数没到上限。
     *
     * <p>服务重启后不需要任何任务表——"还没生成"这件事本身就写在列里。
     */
    List<FileAssetView> findVariantCandidates(@Param("maxAttempts") int maxAttempts,
                                              @Param("limit") int limit);

    // ------------------------------------------------------------------ 孤儿清理

    /** 过期未认领的图，最老的先返回（走部分索引 {@code ix_file_orphan}）。 */
    List<OrphanAsset> findOrphans(@Param("cutoff") long cutoff, @Param("limit") int limit);

    /** 近期已回收的孤儿，用于补删盘（上一轮标记成功但删盘失败的那些）。 */
    List<OrphanAsset> findRecycledOrphans(@Param("since") long since, @Param("limit") int limit);

    /**
     * CAS 回收：只有"仍未被认领且仍是 normal"才改得动。
     *
     * <p>返回 0 不是错误，是"这张图在扫描之后被发布了"，调用方跳过即可。
     */
    int recycleOrphan(@Param("fileId") long fileId, @Param("now") long now);

    // ------------------------------------------------------------------ 回收站

    /** 日记删除：把它的图一起移进回收站，写入与日记同一份的到期时刻。 */
    int recycleForDiary(@Param("diaryId") long diaryId,
                        @Param("purgeAt") long purgeAt,
                        @Param("now") long now,
                        @Param("deletedBy") Long deletedBy);

    /** 日记恢复：把还留在回收站的图拉回 normal（已 purged 的不动，文件已经没了）。 */
    int restoreForDiary(@Param("diaryId") long diaryId);

    /** 这条日记里已经被物理清理的图片序号，升序。 */
    List<Integer> findPurgedSortNos(@Param("diaryId") long diaryId);

    /** 清空回收站：把本家庭还在回收站的图（{@code recycled}）的 {@code purge_at} 拉到此刻。 */
    int expireRecycledOfFamily(@Param("familyId") long familyId, @Param("now") long now);

    /** 到期待清的文件（{@code recycled} 且 {@code purge_at <= now}）。 */
    List<PurgeCandidate> findPurgeCandidates(@Param("now") long now, @Param("limit") int limit);

    /** CAS 认领：recycled → purged。返回 0 表示刚被恢复，不能删盘。 */
    int markPurged(@Param("fileId") long fileId, @Param("now") long now);

    /** 删盘失败时退回 recycled，让下一轮重试。 */
    int revertPurged(@Param("fileId") long fileId);
}
