package io.github.lemnum.growth.application.port;

import io.github.lemnum.growth.application.model.Views.CommentRow;
import io.github.lemnum.growth.application.model.Views.LikeItem;
import java.util.List;
import java.util.Optional;

/**
 * 互动域出站端口：点赞与评论。
 *
 * <p>与 {@link DiaryStore} 分开而不是塞进去，理由是两者的"一致性边界"不同：
 * 日记的每一次写都牵扯图片、审核、幂等键，事务范围大；点赞/评论是单表 + 一个冗余计数，
 * 事务范围小到两条语句。合在一个端口里，迟早有人把"Heavy 日记事务"和"轻互动"混着用。
 *
 * <p><b>可见性判定不在这个端口里做</b>：调用方必须先过 {@code DiaryStore#findRow}
 * （那条 SQL 与时间轴逐字一致），拿到行才允许点进来。这里只负责"写一笔"和"读一批"。
 */
public interface InteractionStore {

    /**
     * 点赞。已赞过返回 false 且<b>不做任何写入</b>（幂等）。
     *
     * <p>实现内部用 {@code INSERT OR IGNORE} 撞唯一键判定首次，命中才把
     * {@code diary.like_count} +1，两步在同一个事务里——先插行后改计数，
     * 反过来在"插入撞键"时就得把 +1 撤回，而中途崩溃会留下一个永远修不回来的虚高计数。
     *
     * @param memberId 点赞人的家庭成员行（同一账号在不同家庭是不同的 member）
     * @return true 表示这次真的新增了一个赞
     */
    boolean like(long diaryId, long familyId, long memberId, long userId, long now);

    /**
     * 取消点赞。本来就没赞过返回 false（幂等）。
     *
     * <p>逻辑删除写 {@code deleted_seq = id} 而不是 1：唯一键是
     * {@code (diary_id, user_id, deleted_seq)}，写 1 会让"点—取—点—取"第二轮撞键。
     */
    boolean unlike(long diaryId, long userId, long now);

    /** 当前用户是否赞过这条（详情页画红心还是空心）。 */
    boolean hasLiked(long diaryId, long userId);

    /**
     * 点赞人列表，按 {@code created_at ASC}（先点的在前，读起来像"谁来了"）。
     *
     * <p>不按成员状态过滤：已退出家庭的点赞要保留并显示原昵称（03 §3）。
     *
     * @param viewerUserId 由实现方算出 {@code mine}，调用方不再遍历比对
     */
    List<LikeItem> listLikes(long diaryId, long viewerUserId);

    /** 权威点赞数。写操作返回后由调用方读一次，避免自己算增量。 */
    int likeCount(long diaryId);

    /** 权威评论数，理由同 {@link #likeCount}。 */
    int commentCount(long diaryId);

    /**
     * 写一条评论，返回主键。
     *
     * <p>与点赞同理：插入评论与 {@code diary.comment_count} +1 必须同一事务，
     * 否则崩溃在中间就得到一个"评论数比评论多"的日记，且没有任何接口能修。
     *
     * <p><b>只有 {@code status='normal'} 的评论才 +1</b>。待审评论计入数量会让别人看到
     * "3 条评论"却只显示 2 条——数量本身就是一种泄漏（有内容被藏起来了）。
     */
    long addComment(CommentDraft draft);

    /**
     * 回填评论的审核结论。
     *
     * <p>通过时顺带 {@code comment_count} +1，驳回则什么都不加——
     * 与 {@link #addComment} 里"只有 normal 才计数"是同一条规则的两次执行。
     *
     * @return false 表示这条评论在审核期间被删了（CAS 在 {@code status='auditing'} 上）
     */
    boolean markCommentAudit(long commentId, String status, String reason);

    /**
     * 评论分页（升序游标，早的在上面，像朋友圈）。
     *
     * @param viewerUserId 可见性要用：通过审核的，或本人发的。审核是异步的，
     *                     作者必须立刻看到自己那条，否则会以为发丢了再发一遍
     * @param cursorTime   上一页最后一条的 {@code created_at}；与 {@code cursorId} 成对，null 表示第一页
     */
    List<CommentRow> pageComments(long diaryId, long viewerUserId, Long childId,
                                  Long cursorTime, Long cursorId, int limit);

    /** 不指定查看宝宝（称谓回落主归属）。 */
    default List<CommentRow> pageComments(long diaryId, long viewerUserId,
                                          Long cursorTime, Long cursorId, int limit) {
        return pageComments(diaryId, viewerUserId, null, cursorTime, cursorId, limit);
    }

    /**
     * 按 id 查一条<b>当前用户看得见</b>的评论。
     *
     * <p>两个调用点：发评论时校验引用目标（顺便取快照）、删评论时判归属。
     * 返回空表示"不存在或已删"，两处都按同样的文案报错，不给"这条存在但你看不到"的探测面。
     *
     * @param childId 查看宝宝（V26 多宝宝日记的作者称谓按查看宝宝算）；null 回落主归属
     */
    Optional<CommentRow> findComment(long diaryId, long commentId, long viewerUserId, Long childId);

    default Optional<CommentRow> findComment(long diaryId, long commentId, long viewerUserId) {
        return findComment(diaryId, commentId, viewerUserId, null);
    }

    /**
     * 逻辑删除一条评论，并把 {@code comment_count} -1。
     *
     * <p>{@code deleted_seq = id} 的理由与点赞相同。计数用
     * {@code MAX(comment_count - 1, 0)} 兜底：历史数据漂移过也不该出现负数。
     *
     * @return false 表示这条已经被删了（并发删除）
     */
    boolean deleteComment(long diaryId, long commentId, long deletedByUserId, long now);

    /**
     * 新评论的写入参数。
     *
     * <p>{@code quote*} 三列由<b>调用方</b>从被引评论里抄好再传进来：端口不做联表，
     * 也不替用例层决定"引用快照抄什么"。抄错了是产品问题，不该藏在一层 SQL 里。
     */
    record CommentDraft(long diaryId, long familyId, long authorMemberId, long authorUserId,
                        Long quoteCommentId, String quoteContent, String quoteAuthorName,
                        String contentType, String content, String status, long now) {
    }
}
