package io.github.lemnum.growth.infrastructure.persistence.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

/**
 * {@code diary_like} 点赞。
 *
 * <p>没有 {@code status} 列，只有 {@code deleted_seq}：点赞是"有/没有"，不是三态。
 * 取消点赞写 {@code deleted_seq = id}（不是 1）——唯一键是
 * {@code (diary_id, user_id, deleted_seq)}，写固定值会让"点—取—点—取"
 * 第二轮撞上第一轮留下的历史行（03 §3）。
 *
 * <p>{@code member_id} 与 {@code user_id} 都存：前者是家庭内身份（同一账号在两家是两个 member），
 * 后者是跨家庭识别"这个人"用的。
 */
@TableName("diary_like")
public class DiaryLike {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long diaryId;
    private Long familyId;
    private Long memberId;
    private Long userId;
    private Long createdAt;
    private Long deletedSeq;
    private Long deletedAt;

    protected DiaryLike() {
        // MP 需要
    }

    private DiaryLike(Draft draft) {
        this.diaryId = draft.diaryId();
        this.familyId = draft.familyId();
        this.memberId = draft.memberId();
        this.userId = draft.userId();
        this.createdAt = draft.now();
        this.deletedSeq = 0L;
    }

    public static DiaryLike of(Draft draft) {
        return new DiaryLike(draft);
    }

    public Long getId() {
        return id;
    }

    public record Draft(long diaryId, long familyId, long memberId, long userId, long now) {
    }
}
