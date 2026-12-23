package io.github.lemnum.growth.infrastructure.persistence.store;

import io.github.lemnum.growth.application.model.Views.CommentRow;
import io.github.lemnum.growth.application.model.Views.LikeItem;
import io.github.lemnum.growth.application.port.InteractionStore;
import io.github.lemnum.growth.infrastructure.persistence.entity.DiaryComment;
import io.github.lemnum.growth.infrastructure.persistence.entity.DiaryLike;
import io.github.lemnum.growth.infrastructure.persistence.mapper.DiaryCommentMapper;
import io.github.lemnum.growth.infrastructure.persistence.mapper.DiaryLikeMapper;
import io.github.lemnum.growth.infrastructure.persistence.mapper.DiaryMapper;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * {@link InteractionStore} 的 MyBatis 实现。
 *
 * <p><b>为什么这个类自己开事务</b>：点赞/评论每次写都是"一行业务记录 + 一个冗余计数"，
 * 两条语句必须同时成立。放在用例层开事务的话，用例内部那几次 Redis/HTTP 之类的调用
 * （本期没有，但以后会加）也会被圈进同一个事务里；放在这里，事务范围就是这两条 UPDATE，
 * 短到 SQLite 的单写者锁不会被用户感知。
 *
 * <p>{@link TransactionTemplate} 默认传播 REQUIRED：万一调用方已经在事务里，
 * 这里会加入而不是嵌套——不会出现"内层提交了、外层回滚"的半个赞。
 */
@Component
public class InteractionStoreImpl implements InteractionStore {

    private final DiaryMapper diaryMapper;
    private final DiaryLikeMapper likeMapper;
    private final DiaryCommentMapper commentMapper;
    private final TransactionTemplate tx;

    public InteractionStoreImpl(DiaryMapper diaryMapper, DiaryLikeMapper likeMapper,
                                DiaryCommentMapper commentMapper, TransactionTemplate tx) {
        this.diaryMapper = diaryMapper;
        this.likeMapper = likeMapper;
        this.commentMapper = commentMapper;
        this.tx = tx;
    }

    /**
     * 点赞：先插行、再 +1，两步一个事务。
     *
     * <p><b>顺序不能反</b>。先 +1 再插行的话，撞唯一键时得把 +1 撤回；撤回本身又要一次写，
     * 而两次写之间进程被杀死就留下一个永远修不回来的虚高计数。先插行后 +1 的最坏情况是
     * "行在了、数没加"，那也是同一事务里回滚掉，不存在中间态。
     */
    @Override
    public boolean like(long diaryId, long familyId, long memberId, long userId, long now) {
        Boolean inserted = tx.execute(status -> {
            int rows = likeMapper.insertIgnore(
                    DiaryLike.of(new DiaryLike.Draft(diaryId, familyId, memberId, userId, now)));
            if (rows == 0) {
                // 已经赞过：幂等成功，但绝不能改计数——这正是"快速连点两次出现 +2"的来源
                return false;
            }
            diaryMapper.incrementLikeCount(diaryId);
            return true;
        });
        return Boolean.TRUE.equals(inserted);
    }

    @Override
    public boolean unlike(long diaryId, long userId, long now) {
        Boolean removed = tx.execute(status -> {
            int rows = likeMapper.cancel(diaryId, userId, now);
            if (rows == 0) {
                return false;
            }
            diaryMapper.decrementLikeCount(diaryId);
            return true;
        });
        return Boolean.TRUE.equals(removed);
    }

    @Override
    public boolean hasLiked(long diaryId, long userId) {
        return likeMapper.countActive(diaryId, userId) > 0;
    }

    @Override
    public List<LikeItem> listLikes(long diaryId, long viewerUserId) {
        return likeMapper.listLikes(diaryId, viewerUserId);
    }

    @Override
    public int likeCount(long diaryId) {
        Integer count = diaryMapper.selectLikeCount(diaryId);
        return count == null ? 0 : count;
    }

    @Override
    public int commentCount(long diaryId) {
        Integer count = diaryMapper.selectCommentCount(diaryId);
        return count == null ? 0 : count;
    }

    @Override
    public long addComment(CommentDraft draft) {
        Long id = tx.execute(status -> {
            DiaryComment comment = DiaryComment.of(new DiaryComment.Draft(
                    draft.diaryId(), draft.familyId(), draft.authorMemberId(), draft.authorUserId(),
                    draft.quoteCommentId(), draft.quoteContent(), draft.quoteAuthorName(),
                    draft.contentType(), draft.content(), draft.status(), draft.now()));
            commentMapper.insertComment(comment);
            // 待审的评论不进计数：别人看到"3 条评论"却只显示 2 条，数量本身就泄漏了"有内容被藏着"
            if ("normal".equals(draft.status())) {
                diaryMapper.incrementCommentCount(draft.diaryId());
            }
            return comment.getId();
        });
        if (id == null) {
            // 只可能在事务被外部标记为 rollback-only 时发生；抛出去比返回 0 好排查
            throw new IllegalStateException("评论写入未返回主键");
        }
        return id;
    }

    @Override
    public boolean markCommentAudit(long commentId, String status, String reason) {
        Boolean updated = tx.execute(txStatus -> {
            // 先取 diaryId：CAS 成功之后这行还是那个日记，但先读能把"没这行"和"状态已变"分开
            Long diaryId = commentMapper.findDiaryId(commentId);
            if (commentMapper.markCommentAudit(commentId, status, reason) == 0) {
                return false;
            }
            if ("normal".equals(status) && diaryId != null) {
                // 审核通过才算数，与 addComment 里"只有 normal 才 +1"是同一条规则
                diaryMapper.incrementCommentCount(diaryId);
            }
            return true;
        });
        return Boolean.TRUE.equals(updated);
    }

    @Override
    public List<CommentRow> pageComments(long diaryId, long viewerUserId, Long childId,
                                         Long cursorTime, Long cursorId, int limit) {
        return commentMapper.pageComments(diaryId, viewerUserId, childId, cursorTime, cursorId, limit);
    }

    @Override
    public Optional<CommentRow> findComment(long diaryId, long commentId, long viewerUserId,
                                            Long childId) {
        return Optional.ofNullable(commentMapper.findComment(diaryId, commentId, viewerUserId, childId));
    }

    @Override
    public boolean deleteComment(long diaryId, long commentId, long deletedByUserId, long now) {
        Boolean removed = tx.execute(status -> {
            int rows = commentMapper.softDelete(diaryId, commentId, deletedByUserId, now);
            if (rows == 0) {
                return false;
            }
            diaryMapper.decrementCommentCount(diaryId);
            return true;
        });
        return Boolean.TRUE.equals(removed);
    }
}
