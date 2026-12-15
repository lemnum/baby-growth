package io.github.lemnum.growth.infrastructure.persistence.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

/**
 * {@code diary} 成长日记。
 *
 * <p>三个时间语义不能混（03 §2）：{@code post_time} 是"记录发生于何时"，可早于
 * {@code created_at}（补录）；排序、筛选、导出全用 {@code post_time}，审计用 {@code created_at}。
 */
@TableName("diary")
public class Diary {

    public static final String STATUS_NORMAL = "normal";
    public static final String AUDIT_PASS = "pass";
    public static final String AUDIT_AUDITING = "auditing";

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long familyId;
    private Long childId;
    private Long authorMemberId;
    private Long authorUserId;
    private String title;
    private String textContent;
    private Integer imageCount;
    private Integer likeCount;
    private Integer commentCount;
    private Long postTime;
    /** 地点（V24）：四列同时为 NULL 表示这条没有标地点。 */
    private String locationName;
    private String locationAddress;
    private Double locationLat;
    private Double locationLng;
    private String status;
    private String auditStatus;
    private String auditRejectReason;
    /** 标题与正文各自的审核结论。空的段不参与审核，落库时直接 pass。 */
    private String titleAuditStatus;
    private String titleAuditReason;
    private String textAuditStatus;
    private String textAuditReason;
    private Integer editCount;
    private Long createdAt;

    /** 自增主键：插入后由 MyBatis-Plus 回填，用例层用它串后续写入。 */
    public Long getId() {
        return id;
    }

    protected Diary() {
        // MP 需要
    }

    private Diary(Draft draft) {
        this.familyId = draft.familyId();
        this.childId = draft.childId();
        this.authorMemberId = draft.authorMemberId();
        this.authorUserId = draft.authorUserId();
        this.title = draft.title();
        this.textContent = draft.textContent();
        this.imageCount = draft.imageCount();
        this.likeCount = 0;
        this.commentCount = 0;
        this.postTime = draft.postTime();
        this.locationName = draft.locationName();
        this.locationAddress = draft.locationAddress();
        this.locationLat = draft.locationLat();
        this.locationLng = draft.locationLng();
        this.status = STATUS_NORMAL;
        this.auditStatus = draft.auditStatus();
        this.titleAuditStatus = draft.titleAuditStatus();
        this.textAuditStatus = draft.textAuditStatus();
        this.editCount = 0;
        this.createdAt = draft.now();
    }

    public static Diary of(Draft draft) {
        return new Diary(draft);
    }

    /** 发布入参。{@code familyId} 必须由 {@code child.family_id} 推导，不接受前端各传一个（08 §0.4.1）。 */
    public record Draft(long familyId, long childId, long authorMemberId, long authorUserId,
                        String title, String textContent, int imageCount, long postTime,
                        String locationName, String locationAddress,
                        Double locationLat, Double locationLng,
                        String auditStatus, String titleAuditStatus, String textAuditStatus,
                        long now) {
    }
}
