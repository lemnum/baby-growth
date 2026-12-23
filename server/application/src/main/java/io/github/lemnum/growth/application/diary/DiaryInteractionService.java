package io.github.lemnum.growth.application.diary;

import io.github.lemnum.growth.application.audit.AuditDispatcher;
import io.github.lemnum.growth.application.error.BizException;
import io.github.lemnum.growth.application.family.FamilyService;
import io.github.lemnum.growth.application.model.Views.CommentRow;
import io.github.lemnum.growth.application.model.Views.CommentView;
import io.github.lemnum.growth.application.model.Views.LikeItem;
import io.github.lemnum.growth.application.model.Views.LikeState;
import io.github.lemnum.growth.application.model.Views.MemberView;
import io.github.lemnum.growth.application.port.DiaryStore;
import io.github.lemnum.growth.application.port.InteractionStore;
import java.time.Clock;
import java.util.List;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * 点赞与评论用例（03 §3、§2.4）。
 *
 * <p>三条贯穿全类的约束：
 * <ol>
 *   <li><b>可见性复用日记那条 SQL</b>：入口一律先过 {@link DiaryStore#findRow}。
 *       另写一条"这条日记能不能互动"的条件，迟早与时间轴/详情漂移，
 *       漂移的方向通常是"列表看不到、但能靠猜 id 点赞"。</li>
 *   <li><b>点赞与评论都受开关约束，但"取消点赞"不受</b>：点赞原本是零成本轻互动，
 *       后来加成可配置项（`diary.like`）——有的家庭就是不想被人挨条点一遍。
 *       但<b>取消永远放行</b>：开关一关，已经点过的人连撤都撤不掉，那条红心就成了
 *       一个关不掉的钉子，比不能点赞更难受。评论是内容生产，受 {@code diary.comment} 约束（03 §3）。</li>
 *   <li><b>审核异步，未出结论的评论只有作者自己看得见</b>：评论短、重打成本低，
 *       但仍然不能"先放出来再说"——违规内容传播一秒就够。落库即 {@code auditing}，
 *       列表 SQL 对作者放开、对家人隐藏，后台出结果后再改状态。</li>
 * </ol>
 */
@Service
public class DiaryInteractionService {

    private static final Logger log = LoggerFactory.getLogger(DiaryInteractionService.class);

    /** 评论长度上限。朋友圈量级的一句话，200 字足够；超了几乎必然是粘贴。 */
    private static final int MAX_COMMENT_TEXT = 200;

    private static final int MAX_PAGE_SIZE = 50;
    private static final int DEFAULT_PAGE_SIZE = 20;

    /**
     * 表情编码格式：{@code [smile]}、{@code [heart_beat]}。
     *
     * <p><b>只校验格式，不校验枚举</b>。枚举放后端等于"新增一个表情要发一次版"，
     * 而它并不构成安全边界——能发什么表情由审核与前端共同决定，后端只负责
     * "别让一段自由文本冒充表情绕过审核"。03 §2.4 原文写的是"后端白名单校验"，
     * 这里是刻意的收紧/放宽：格式白名单，枚举留给前端。
     */
    private static final Pattern EMOJI_CODE = Pattern.compile("^\\[[a-z][a-z0-9_]{0,19}\\]$");

    public static final String TYPE_EMOJI = "emoji";
    public static final String TYPE_TEXT = "text";

    private final DiaryStore diaries;
    private final InteractionStore interactions;
    private final FamilyService familyService;
    /** 评论审核也在后台跑：发表即返回，作者立刻能看到自己那条（带"审核中"标记）。 */
    private final AuditDispatcher auditDispatch;
    private final Clock clock;

    public DiaryInteractionService(DiaryStore diaries, InteractionStore interactions,
                                   FamilyService familyService, AuditDispatcher auditDispatch,
                                   Clock clock) {
        this.diaries = diaries;
        this.interactions = interactions;
        this.familyService = familyService;
        this.auditDispatch = auditDispatch;
        this.clock = clock;
    }

    /** 发表评论的结果：带上权威 {@code commentCount}，前端用它覆盖本地 +1 的估算值。 */
    public record CommentCreated(CommentView comment, int commentCount) {
    }

    /** 删评论的结果，理由同 {@link CommentCreated}。 */
    public record CommentRemoved(long commentId, int commentCount) {
    }

    // ------------------------------------------------------------------ 点赞

    /**
     * 点赞（幂等）。
     *
     * <p>重复点返回 200 且 {@code liked=true}：前端的交互是"单击切换"，本地已经把红心点亮了，
     * 服务端再抛 409 只会让用户看到一次无意义的"刷新当前页"。
     */
    public LikeState like(long userId, long familyId, long diaryId) {
        MemberView member = requireVisible(userId, familyId, diaryId, true);
        if (!familyService.switchAllows(familyId, member, "diary.like")) {
            throw BizException.forbidden(3007, "创建者已关闭点赞权限");
        }
        interactions.like(diaryId, familyId, member.id(), userId, clock.millis());
        return new LikeState(diaryId, true, interactions.likeCount(diaryId));
    }

    /**
     * 取消点赞（幂等）。本来没赞也返回 200 + {@code liked=false}，理由同上。
     *
     * <p><b>刻意不判 {@code diary.like}</b>：开关只约束"点赞"，不约束"撤销"。
     * 若这里也判，开关关掉之后已经点过的人每次进详情页都看到一颗点不动的红心。
     */
    public LikeState unlike(long userId, long familyId, long diaryId) {
        requireVisible(userId, familyId, diaryId, true);
        interactions.unlike(diaryId, userId, clock.millis());
        return new LikeState(diaryId, false, interactions.likeCount(diaryId));
    }

    /**
     * 点赞人列表。
     *
     * <p>读操作不要求家庭 {@code writable}：冷静期里成员仍能看已有互动（07 §2.2）。
     */
    public List<LikeItem> likes(long userId, long familyId, long diaryId) {
        MemberView member = requireVisible(userId, familyId, diaryId, false);
        // 角色档位只回给创建者（见 Views.LikeItem 的注释）
        boolean canSeeRole = member.owner();
        return interactions.listLikes(diaryId, userId).stream()
                .map(item -> new LikeItem(item.userId(), item.nickname(),
                        canSeeRole ? item.role() : null, item.mine(), item.createdAt()))
                .toList();
    }

    // ------------------------------------------------------------------ 评论

    /**
     * 评论列表（升序游标）。
     *
     * @param cursorTime 上一页最后一条的 {@code createdAt}，与 {@code cursorId} 成对
     */
    public List<CommentView> comments(long userId, long familyId, long diaryId,
                                      Long cursorTime, Long cursorId, Integer limit) {
        return comments(userId, familyId, diaryId, null, cursorTime, cursorId, limit);
    }

    /**
     * 评论列表（指定查看宝宝口径）。
     *
     * @param childId 从哪个宝宝首页进入详情（决定评论作者称谓按哪个宝宝算）；null 回落主归属
     */
    public List<CommentView> comments(long userId, long familyId, long diaryId, Long childId,
                                      Long cursorTime, Long cursorId, Integer limit) {
        MemberView member = requireVisible(userId, familyId, diaryId, false);
        return interactions.pageComments(diaryId, userId, childId, cursorTime, cursorId, pageSize(limit))
                .stream()
                .map(row -> CommentView.of(row, userId, canDeleteComment(row, member, userId),
                        member.owner()))
                .toList();
    }

    /**
     * 发表评论（或表情）。
     *
     * <p>顺序：鉴权 → 开关 → 校验内容 → 校验引用 → <b>审核</b> → 落库。
     * 审核必须在引用校验之后：引用目标不存在时先跑一次网络往返纯属浪费，
     * 而且会让"引用已失效"的报错来得比审核慢一个数量级。
     *
     * @param quoteCommentId 引用的评论；可空。被引评论已删 → 400/1025，不静默丢弃引用
     */
    public CommentCreated postComment(long userId, long familyId, long diaryId,
                                      String contentType, String content, Long quoteCommentId) {
        return postComment(userId, familyId, diaryId, contentType, content, quoteCommentId, null);
    }

    /** 发评论（指定查看宝宝口径，决定引用快照与返回评论里的作者称谓）。 */
    public CommentCreated postComment(long userId, long familyId, long diaryId,
                                      String contentType, String content, Long quoteCommentId,
                                      Long childId) {
        MemberView member = requireVisible(userId, familyId, diaryId, true);
        if (!familyService.switchAllows(familyId, member, "diary.comment")) {
            throw BizException.forbidden(3007, "创建者已关闭评论权限");
        }

        String type = normalizeType(contentType);
        String text = normalizeContent(type, content);

        // 引用校验放在审核之前：目标不存在就没必要再去问一次审核服务
        String quoteContent = null;
        String quoteAuthorName = null;
        if (quoteCommentId != null) {
            CommentRow quoted = interactions.findComment(diaryId, quoteCommentId, userId, childId)
                    .orElseThrow(() -> BizException.badRequest(1025, "引用的评论不存在或已删除，请刷新后重试"));
            // 快照，不是外键：被引评论随时会被删，回查只能显示"该评论已删除"（03 §2.4）
            quoteContent = quoted.content();
            // 快照里存"人话"：优先家庭称谓（妈妈），没设过才回落到昵称，都没有给"家人"。
            // 存空串的话，回复条上会出现"回复 ：…"，比不显示还怪。
            quoteAuthorName = quoted.authorRelation() != null && !quoted.authorRelation().isBlank()
                    ? quoted.authorRelation()
                    : (quoted.authorName() == null || quoted.authorName().isBlank()
                            ? "家人" : quoted.authorName());
        }

        // 表情是白名单编码，不送审也就不扣额度：它不会产生任何一次外部调用，也没有可审的内容
        boolean needsAudit = TYPE_TEXT.equals(type);
        long commentId = interactions.addComment(new InteractionStore.CommentDraft(
                diaryId, familyId, member.id(), userId,
                quoteCommentId, quoteContent, quoteAuthorName, type, text,
                needsAudit ? "auditing" : "normal", clock.millis()));

        if (needsAudit) {
            // 落库之后再排队：审核期间作者自己看得见（列表 SQL 对作者放开），
            // 家人看不到——刚发的评论立刻从自己视野里消失，会让人以为发丢了再发一遍
            auditDispatch.submitComment(commentId, userId, text);
        }

        CommentRow row = interactions.findComment(diaryId, commentId, userId, childId)
                .orElseThrow(() -> BizException.notFound(4009, "评论不存在或已删除"));
        return new CommentCreated(
                CommentView.of(row, userId, canDeleteComment(row, member, userId), member.owner()),
                interactions.commentCount(diaryId));
    }

    /**
     * 删除评论：创建者能删任何人的，其他人只能删自己的且受 {@code comment.delete.own} 约束。
     *
     * <p><b>不是作者也不是创建者 → 403/3007</b>，与日记删除同一套语义：
     * 删别人的话是管理行为，创建者有；改写别人的内容不是。
     */
    public CommentRemoved deleteComment(long userId, long familyId, long diaryId, long commentId) {
        MemberView member = requireVisible(userId, familyId, diaryId, true);
        CommentRow row = interactions.findComment(diaryId, commentId, userId)
                .orElseThrow(() -> BizException.notFound(4009, "评论不存在或已删除"));
        if (!canDeleteComment(row, member, userId)) {
            throw BizException.forbidden(3007, "没有删除这条评论的权限");
        }
        if (!interactions.deleteComment(diaryId, commentId, userId, clock.millis())) {
            // CAS 失败：另一个端刚删掉了。与日记删除一致，不假装成功
            throw BizException.notFound(4009, "评论不存在或已删除");
        }
        return new CommentRemoved(commentId, interactions.commentCount(diaryId));
    }

    // ------------------------------------------------------------------ 供 DiaryService 复用的判定

    /** 当前用户是否赞过（详情页画红心还是空心）。 */
    public boolean hasLiked(long diaryId, long userId) {
        return interactions.hasLiked(diaryId, userId);
    }

    /**
     * 能不能评论 = 家庭可写 + 开关允许。
     *
     * <p>抽成公开方法给 {@code DiaryService.detail} 用：详情页要把"评论"按钮的状态一起发下去，
     * 而不是让前端自己拼"我是家长吗 + 开关开了吗"两条规则——规则写两处必有一处先漂移。
     */
    public boolean canComment(MemberView member) {
        return member.active()
                && familyService.switchAllows(member.familyId(), member, "diary.comment");
    }

    /**
     * 能不能点赞 = 家庭可写 + 开关允许。
     *
     * <p>同样抽成公开方法给详情用：前端拿到 {@code canLike=false} 时红心<b>仍然可点（取消）</b>，
     * 只有"再点赞"会被拒。这条不对称的规则必须由服务端一处说清，
     * 让前端自己在两个分支里判断它，迟早写成"关了就把红心整个禁用"。
     */
    public boolean canLike(MemberView member) {
        return member.active()
                && familyService.switchAllows(member.familyId(), member, "diary.like");
    }

    // ------------------------------------------------------------------ 内部

    /**
     * 家庭鉴权 + 日记可见性。
     *
     * <p>{@link DiaryStore#findRow} 的条件与时间轴逐字一致，所以"查不到"等价于
     * "这个人不该看见这条日记"，统一 404，不区分"不存在"与"无权看"。
     */
    private MemberView requireVisible(long userId, long familyId, long diaryId, boolean writable) {
        MemberView member = familyService.requireMember(familyId, userId, writable);
        diaries.findRow(familyId, diaryId, userId)
                .orElseThrow(() -> BizException.notFound(4006, "日记不存在或已删除"));
        return member;
    }

    private boolean canDeleteComment(CommentRow row, MemberView member, long userId) {
        if (!member.active()) {
            return false;
        }
        if (member.owner()) {
            return true;
        }
        return row.authorUserId() == userId
                && familyService.switchAllows(member.familyId(), member, "comment.delete.own");
    }

    /** 缺省按 text：老客户端不传 {@code contentType} 时不该被当成非法请求。 */
    private static String normalizeType(String contentType) {
        if (contentType == null || contentType.isBlank()) {
            return TYPE_TEXT;
        }
        String type = contentType.trim();
        if (!TYPE_TEXT.equals(type) && !TYPE_EMOJI.equals(type)) {
            throw BizException.badRequest(1024, "评论类型只能是 text 或 emoji");
        }
        return type;
    }

    private static String normalizeContent(String type, String content) {
        String trimmed = content == null ? "" : content.trim();
        if (trimmed.isEmpty()) {
            throw BizException.badRequest(1024, "评论内容不能为空");
        }
        if (TYPE_EMOJI.equals(type)) {
            if (!EMOJI_CODE.matcher(trimmed).matches()) {
                throw BizException.badRequest(1024, "表情编码格式不正确");
            }
            return trimmed;
        }
        if (trimmed.length() > MAX_COMMENT_TEXT) {
            throw BizException.badRequest(1024, "评论最多 " + MAX_COMMENT_TEXT + " 个字");
        }
        return trimmed;
    }

    /**
     * 评论送审。
     *
     * <p><b>表情不送审</b>：内容是白名单格式的编码（{@code [smile]}），不是用户自由输入，
     * 送过去只会拿到一个恒定的"通过"，白跑一次往返还多一份日志噪声。
     *
     * <p><b>PENDING 一律放行</b>，与图片上传同一个取舍：把"审核没回话"当成"拦住"，
     * 会让审核服务抖一下全家都发不出评论；而评论是家庭内可见的短文本，风险敞口远小于
     * 公开内容。代价是接口故障期间全部放行，所以这条日志必须是 WARN 以上，要能进监控。
     */
    private static int pageSize(Integer limit) {
        return limit == null || limit <= 0 ? DEFAULT_PAGE_SIZE : Math.min(limit, MAX_PAGE_SIZE);
    }
}
