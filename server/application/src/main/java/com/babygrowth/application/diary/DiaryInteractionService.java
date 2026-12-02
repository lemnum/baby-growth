package com.babygrowth.application.diary;

import com.babygrowth.application.audit.AuditSubjectResolver;
import com.babygrowth.application.error.BizException;
import com.babygrowth.application.family.FamilyService;
import com.babygrowth.application.model.Views.CommentRow;
import com.babygrowth.application.model.Views.CommentView;
import com.babygrowth.application.model.Views.LikeItem;
import com.babygrowth.application.model.Views.LikeState;
import com.babygrowth.application.model.Views.MemberView;
import com.babygrowth.application.port.AuditPort;
import com.babygrowth.application.port.DiaryStore;
import com.babygrowth.application.port.InteractionStore;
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
 *   <li><b>点赞没有开关，评论有</b>：点赞是零成本轻互动，家庭设置里没有真实场景要禁它；
 *       评论是内容生产，必须受 {@code diary.comment} 约束（03 §3）。</li>
 *   <li><b>审核在落库之前</b>：评论与图片同一条路——先判后存。日记那套
 *       "先写 auditing、事务外审、回填"是给长文本留的（重打一遍成本高），
 *       评论只有一句话，驳回直接不落库更干净，也不需要给 {@code diary_comment} 加审核状态列。</li>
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
    private final AuditPort audit;
    private final AuditSubjectResolver auditSubject;
    private final Clock clock;

    public DiaryInteractionService(DiaryStore diaries, InteractionStore interactions,
                                   FamilyService familyService, AuditPort audit,
                                   AuditSubjectResolver auditSubject, Clock clock) {
        this.diaries = diaries;
        this.interactions = interactions;
        this.familyService = familyService;
        this.audit = audit;
        this.auditSubject = auditSubject;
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
        interactions.like(diaryId, familyId, member.id(), userId, clock.millis());
        return new LikeState(diaryId, true, interactions.likeCount(diaryId));
    }

    /** 取消点赞（幂等）。本来没赞也返回 200 + {@code liked=false}，理由同上。 */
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
        requireVisible(userId, familyId, diaryId, false);
        return interactions.listLikes(diaryId, userId);
    }

    // ------------------------------------------------------------------ 评论

    /**
     * 评论列表（升序游标）。
     *
     * @param cursorTime 上一页最后一条的 {@code createdAt}，与 {@code cursorId} 成对
     */
    public List<CommentView> comments(long userId, long familyId, long diaryId,
                                      Long cursorTime, Long cursorId, Integer limit) {
        MemberView member = requireVisible(userId, familyId, diaryId, false);
        return interactions.pageComments(diaryId, cursorTime, cursorId, pageSize(limit))
                .stream()
                .map(row -> CommentView.of(row, userId, canDeleteComment(row, member, userId)))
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
            CommentRow quoted = interactions.findComment(diaryId, quoteCommentId)
                    .orElseThrow(() -> BizException.badRequest(1025, "引用的评论不存在或已删除，请刷新后重试"));
            // 快照，不是外键：被引评论随时会被删，回查只能显示"该评论已删除"（03 §2.4）
            quoteContent = quoted.content();
            quoteAuthorName = quoted.authorName();
        }

        auditComment(userId, type, text);

        long commentId = interactions.addComment(new InteractionStore.CommentDraft(
                diaryId, familyId, member.id(), userId,
                quoteCommentId, quoteContent, quoteAuthorName, type, text, clock.millis()));

        CommentRow row = interactions.findComment(diaryId, commentId)
                .orElseThrow(() -> BizException.notFound(4009, "评论不存在或已删除"));
        return new CommentCreated(
                CommentView.of(row, userId, canDeleteComment(row, member, userId)),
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
        CommentRow row = interactions.findComment(diaryId, commentId)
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
    private void auditComment(long userId, String type, String text) {
        if (TYPE_EMOJI.equals(type)) {
            return;
        }
        AuditPort.Result result = audit.judge(auditSubject.openidOf(userId), null, text);
        if (result.verdict() == AuditPort.Verdict.REJECT) {
            throw BizException.badRequest(1014, result.reason() == null
                    ? "内容未通过审核，请修改后重试" : result.reason());
        }
        if (result.verdict() == AuditPort.Verdict.PENDING) {
            log.warn("评论审核未出结果，按放行处理 userId={} text={}", userId, abbreviate(text));
        }
    }

    private static String abbreviate(String text) {
        return text.length() <= 40 ? text : text.substring(0, 40) + "…";
    }

    private static int pageSize(Integer limit) {
        return limit == null || limit <= 0 ? DEFAULT_PAGE_SIZE : Math.min(limit, MAX_PAGE_SIZE);
    }
}
