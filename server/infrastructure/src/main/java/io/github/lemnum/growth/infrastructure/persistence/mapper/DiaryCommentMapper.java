package io.github.lemnum.growth.infrastructure.persistence.mapper;

import io.github.lemnum.growth.application.model.Views.CommentRow;
import io.github.lemnum.growth.infrastructure.persistence.entity.DiaryComment;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import java.util.List;
import org.apache.ibatis.annotations.Param;

/** {@code diary_comment} Mapper。 */
public interface DiaryCommentMapper extends BaseMapper<DiaryComment> {

    /** 写一条评论，自增主键回填到 {@code comment.getId()}。 */
    int insertComment(DiaryComment comment);

    /**
     * 评论分页：按 {@code created_at ASC, id ASC} 游标向后。
     *
     * <p>升序而不是倒序：评论像朋友圈，早的在上面。倒序会让"新评论出现在顶部"，
     * 而用户刚在底部点完发送，得往上滚才看得到自己刚发的那条。
     *
     * <p>可见性：通过审核的，或自己发的。审核是异步的，作者必须能立刻看到自己刚发的那条，
     * 否则会以为发丢了再发一遍。
     *
     * <p>走 {@code ix_comment_diary(diary_id, deleted_seq, created_at)}。
     */
    List<CommentRow> pageComments(@Param("diaryId") long diaryId,
                                  @Param("viewerUserId") long viewerUserId,
                                  @Param("childId") Long childId,
                                  @Param("cursorTime") Long cursorTime,
                                  @Param("cursorId") Long cursorId,
                                  @Param("limit") int limit);

    /**
     * 按 id 查一条未删除、且当前用户看得见的评论（引用校验 + 删除判归属）。
     *
     * @param childId 查看宝宝（决定作者称谓按哪个宝宝算）；null 回落主归属
     */
    CommentRow findComment(@Param("diaryId") long diaryId, @Param("commentId") long commentId,
                           @Param("viewerUserId") long viewerUserId,
                           @Param("childId") Long childId);

    /**
     * 回填审核结论（CAS 在 {@code status='auditing'} 上）。
     *
     * @return 0 表示这条评论在审核期间被删了，迟到的结论无处可写
     */
    int markCommentAudit(@Param("commentId") long commentId,
                         @Param("status") String status,
                         @Param("reason") String reason);

    /** 审核通过后要给哪条日记的 {@code comment_count} +1。 */
    Long findDiaryId(@Param("commentId") long commentId);

    /**
     * 逻辑删除评论：{@code deleted_seq = id}，CAS 在 {@code deleted_seq = 0} 上。
     *
     * @return 0 表示已被别人删掉（并发删除）
     */
    int softDelete(@Param("diaryId") long diaryId, @Param("commentId") long commentId,
                   @Param("deletedBy") long deletedBy, @Param("now") long now);
}
