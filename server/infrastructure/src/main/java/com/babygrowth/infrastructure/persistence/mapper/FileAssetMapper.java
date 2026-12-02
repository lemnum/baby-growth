package com.babygrowth.infrastructure.persistence.mapper;

import com.babygrowth.application.model.Views.FileAssetView;
import com.babygrowth.application.model.Views.ImageRef;
import com.babygrowth.infrastructure.persistence.entity.FileAsset;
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
}
