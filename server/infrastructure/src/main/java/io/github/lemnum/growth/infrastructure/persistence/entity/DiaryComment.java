package io.github.lemnum.growth.infrastructure.persistence.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

/**
 * {@code diary_comment} 评论：扁平 + 引用，<b>没有 parent_id</b>。
 *
 * <p>产品形态对标朋友圈——评论不能被回复，只能被引用（03 §2.4）。所以既不需要
 * 树结构，也不需要 {@code reply_to_user_id}：引用处显示的是发布那一刻抄下来的快照，
 * 被引评论删了也不影响"我在回复什么"。
 *
 * <p>{@code quote_content} / {@code quote_author_name} 是快照而不是外键投影，
 * 这是这张表唯一一个"故意冗余"的地方。
 */
@TableName("diary_comment")
public class DiaryComment {

    public static final String TYPE_EMOJI = "emoji";
    public static final String TYPE_TEXT = "text";

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long diaryId;
    private Long familyId;
    private Long authorMemberId;
    private Long authorUserId;
    private Long quoteCommentId;
    private String quoteContent;
    private String quoteAuthorName;
    private String contentType;
    private String content;
    private String status;
    private Long createdAt;
    private Long deletedSeq;

    protected DiaryComment() {
        // MP 需要
    }

    private DiaryComment(Draft draft) {
        this.diaryId = draft.diaryId();
        this.familyId = draft.familyId();
        this.authorMemberId = draft.authorMemberId();
        this.authorUserId = draft.authorUserId();
        this.quoteCommentId = draft.quoteCommentId();
        this.quoteContent = draft.quoteContent();
        this.quoteAuthorName = draft.quoteAuthorName();
        this.contentType = draft.contentType();
        this.content = draft.content();
        this.status = draft.status();
        this.createdAt = draft.now();
        this.deletedSeq = 0L;
    }

    public static DiaryComment of(Draft draft) {
        return new DiaryComment(draft);
    }

    public Long getId() {
        return id;
    }

    /**
     * @param status {@code normal}（表情，不送审）或 {@code auditing}（文字，等异步结果）。
     *               不在这里写死 normal：写死了所有评论都"已通过"，异步审核就没了意义
     */
    public record Draft(long diaryId, long familyId, long authorMemberId, long authorUserId,
                        Long quoteCommentId, String quoteContent, String quoteAuthorName,
                        String contentType, String content, String status, long now) {
    }
}
