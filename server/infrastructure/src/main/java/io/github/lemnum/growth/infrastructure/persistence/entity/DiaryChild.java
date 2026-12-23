package io.github.lemnum.growth.infrastructure.persistence.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

/**
 * {@code diary_child} 日记与宝宝的多对多关联（V26）。
 *
 * <p>一条日记至少关联一个宝宝，其中恰好一条 {@code is_primary = 1}（与 {@code diary.child_id} 一致）。
 * 解除关联写 {@code deleted_seq = id}（不是 1）——唯一索引是
 * {@code (diary_id, child_id, deleted_seq)}，写固定值会让"关联—解除—再关联"第二轮撞上历史行。
 */
@TableName("diary_child")
public class DiaryChild {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long diaryId;
    private Long familyId;
    private Long childId;
    private Integer isPrimary;
    private Long createdAt;
    private Long deletedSeq;

    protected DiaryChild() {
        // MP 需要
    }

    private DiaryChild(Draft draft) {
        this.diaryId = draft.diaryId();
        this.familyId = draft.familyId();
        this.childId = draft.childId();
        this.isPrimary = draft.primary() ? 1 : 0;
        this.createdAt = draft.now();
        this.deletedSeq = 0L;
    }

    public static DiaryChild of(Draft draft) {
        return new DiaryChild(draft);
    }

    public Long getId() {
        return id;
    }

    public record Draft(long diaryId, long familyId, long childId, boolean primary, long now) {
    }
}
