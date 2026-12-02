package com.babygrowth.application.port;

import com.babygrowth.application.model.Views.FileAssetView;
import com.babygrowth.application.model.Views.ImageRef;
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
}
