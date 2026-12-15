package io.github.lemnum.growth.infrastructure.persistence.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

/**
 * {@code file_asset} 文件资产。
 *
 * <p>三个字段的组合决定了这条记录的生命周期，别只看其中一个：
 * {@code biz_type}/{@code biz_id} 为空 = 上传了但还没人认领（孤儿）；
 * {@code status} 三态（normal/recycled/purged）才是"还在不在"的真相。
 */
@TableName("file_asset")
public class FileAsset {

    public static final String STORAGE_LOCAL = "local";
    public static final String STATUS_NORMAL = "normal";

    @TableId(type = IdType.AUTO)
    private Long id;

    private String storageType;
    private String path;
    private String url;
    private Long size;
    private String mime;
    private Integer width;
    private Integer height;
    private Long familyId;
    /** 上传阶段必须为空：有值就等于"已被某条业务认领"，绑定时的 CAS 会跳过它。 */
    private String bizType;
    private Long bizId;
    private Long uploaderId;
    private String status;
    /** 这张图自己的审核结论：上传时一律 auditing，发布时才有结果。 */
    private String auditStatus;
    private String auditReason;
    private Long createdAt;

    protected FileAsset() {
        // MP 需要
    }

    private FileAsset(Draft draft) {
        this.storageType = STORAGE_LOCAL;
        this.path = draft.path();
        this.url = draft.url();
        this.size = draft.size();
        this.mime = draft.mime();
        this.width = draft.width();
        this.height = draft.height();
        this.familyId = draft.familyId();
        this.bizType = null;
        this.bizId = null;
        this.uploaderId = draft.uploaderId();
        this.status = STATUS_NORMAL;
        this.auditStatus = draft.auditStatus();
        this.createdAt = draft.now();
    }

    public static FileAsset of(Draft draft) {
        return new FileAsset(draft);
    }

    public Long getId() {
        return id;
    }

    /** 上传结果。{@code familyId} 在落库时就定下，发布时才能校验"不许用别人家的图"。 */
    public record Draft(long familyId, String path, String url, long size, String mime,
                        int width, int height, long uploaderId, String auditStatus, long now) {
    }
}
