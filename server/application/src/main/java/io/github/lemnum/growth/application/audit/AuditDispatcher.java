package io.github.lemnum.growth.application.audit;

import io.github.lemnum.growth.application.model.Views.FileAssetView;
import io.github.lemnum.growth.application.port.AuditPort;
import io.github.lemnum.growth.application.port.DiaryStore;
import io.github.lemnum.growth.application.port.FileStoragePort;
import io.github.lemnum.growth.application.port.FileStore;
import io.github.lemnum.growth.application.port.InteractionStore;
import java.io.UncheckedIOException;
import java.time.Clock;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

/**
 * 把审核搬到后台跑：发布接口立刻返回"待审中"，审核结果稍后回填。
 *
 * <p><b>为什么必须异步</b>：审核是一次（或 N 次）HTTP 往返，一条九图的日记最坏要几十秒。
 * 让用户在发布按钮上等这么久，等于用一个"看起来卡死"的界面换一个"内容已通过"的确定结论——
 * 而结论本身并不需要当场知道：待审的内容只有作者自己看得见，家人本来就看不到。
 *
 * <p><b>为什么是单线程</b>：SQLite 只有一个写者（连接池也是 1）。审核回来要写
 * {@code diary} 和 {@code file_asset}，并发回填会和用户请求抢锁；而审核本身是外部调用，
 * 多线程只能让"我们发出的请求"更多，不会让"审核更快出结果"。串行反而让"谁先审完"可预测。
 *
 * <p><b>为什么任务里绝不持有事务</b>：网络 IO 在事务里会把整库锁住（07 §0.3）。
 * 这里的顺序是"读 → 调外部 → 写回去"，每次写都是一条独立 UPDATE，中间没有长事务。
 *
 * <p><b>队列满了会丢任务</b>：丢掉的任务对应的内容停在 {@code auditing}，
 * 也就是"只有作者自己看得见"。这是安全的降级方向——宁可少审，不可误放。
 */
@Component
public class AuditDispatcher {

    private static final Logger log = LoggerFactory.getLogger(AuditDispatcher.class);

    private final Executor executor;
    private final AuditPort audit;
    private final AuditQuota quota;
    private final AuditSubjectResolver subjects;
    private final DiaryStore diaries;
    private final FileStore files;
    private final FileStoragePort storage;
    private final InteractionStore interactions;
    private final Clock clock;
    private final io.github.lemnum.growth.application.notification.DiaryPublishedNotifier diaryNotifier;

    public AuditDispatcher(@Qualifier("auditExecutor") Executor executor,
                           AuditPort audit, AuditQuota quota, AuditSubjectResolver subjects,
                           DiaryStore diaries, FileStore files, FileStoragePort storage,
                           InteractionStore interactions, Clock clock,
                           io.github.lemnum.growth.application.notification.DiaryPublishedNotifier diaryNotifier) {
        this.executor = executor;
        this.audit = audit;
        this.quota = quota;
        this.subjects = subjects;
        this.diaries = diaries;
        this.files = files;
        this.storage = storage;
        this.interactions = interactions;
        this.clock = clock;
        this.diaryNotifier = diaryNotifier;
    }

    /**
     * 提交一条日记的审核（标题、正文、每张图各一次调用）。
     *
     * <p>配额不足时<b>不提交</b>，内容停在待审：用户的东西已经落库了，只是这一刻没有结论。
     *
     * @param imageFileIds 本条日记挂的图；顺序与 {@code sort_no} 一致，方便把"第几张"报给用户
     * @return true 表示已排队等审核；false 表示额度不足或队列已满，内容保持待审
     */
    public boolean submitDiary(long diaryId, long authorUserId, String title, String text,
                               List<Long> imageFileIds) {
        int textCount = (title == null ? 0 : 1) + (text == null ? 0 : 1);
        int imageCount = imageFileIds.size();
        if (textCount == 0 && imageCount == 0) {
            // 理论上不会走到：发布要求三项至少一项。真到了这里说明是纯图片/纯文字的空壳，
            // 直接把聚合刷成 pass，不要留一条永远待审的记录
            diaries.refreshAudit(diaryId, clock.millis());
            // 这条分支没有异步审核，同样要在可见后通知家人
            try {
                diaryNotifier.onDiaryReviewed(diaryId);
            } catch (RuntimeException notifyEx) {
                log.warn("新日记通知失败（不影响审核结果）diaryId={}", diaryId, notifyEx);
            }
            return true;
        }
        if (!quota.tryReserve(textCount, imageCount)) {
            log.warn("审核额度不足，本条日记保持待审 diaryId={} 文本 {} 图 {}",
                    diaryId, textCount, imageCount);
            return false;
        }
        try {
            executor.execute(() -> runDiary(diaryId, authorUserId, title, text, imageFileIds));
            return true;
        } catch (RejectedExecutionException ex) {
            // 队列满：内容已经落库、停在待审。这里只丢"审核"这件事，不丢用户的内容
            log.warn("审核队列已满，本条日记保持待审 diaryId={}", diaryId);
            return false;
        }
    }

    /**
     * 提交一条评论的审核。
     *
     * <p>表情不送审（内容是白名单编码，送过去只会拿到恒定的通过），调用方负责不提交。
     */
    public boolean submitComment(long commentId, long authorUserId, String text) {
        if (!quota.tryReserve(1, 0)) {
            log.warn("审核额度不足，本条评论保持待审 commentId={}", commentId);
            return false;
        }
        try {
            executor.execute(() -> runComment(commentId, authorUserId, text));
            return true;
        } catch (RejectedExecutionException ex) {
            log.warn("审核队列已满，本条评论保持待审 commentId={}", commentId);
            return false;
        }
    }

    // ------------------------------------------------------------------ 后台任务

    private void runDiary(long diaryId, long authorUserId, String title, String text,
                          List<Long> imageFileIds) {
        long started = System.currentTimeMillis();
        String openid = subjects.openidOf(authorUserId);
        try {
            if (title != null) {
                applyText(diaries::markTitleAudit, title, null, openid, diaryId, "标题");
            }
            if (text != null) {
                applyText(diaries::markTextAudit, null, text, openid, diaryId, "正文");
            }
            for (long fileId : imageFileIds) {
                auditOneImage(fileId, openid, diaryId);
            }
            // 图片的结论写在 file_asset 上，聚合要单独刷一次
            diaries.refreshAudit(diaryId, clock.millis());
            // 审核回填 pass 之后才推：发布那一刻日记还是 auditing，不能提前推给用户。
            // 通知失败不影响审核结论（通知有自己的配额/幂等/回补机制），所以单独兜异常。
            try {
                diaryNotifier.onDiaryReviewed(diaryId);
            } catch (RuntimeException notifyEx) {
                log.warn("新日记通知失败（不影响审核结果）diaryId={}", diaryId, notifyEx);
            }
            log.info("日记审核完成 diaryId={} 文本 {} 图 {} 耗时 {}ms",
                    diaryId, title == null ? 0 : 1, imageFileIds.size(),
                    System.currentTimeMillis() - started);
        } catch (RuntimeException ex) {
            // 单条失败不能影响后面排队的：状态留在待审是安全方向，日志要能定位是哪条
            log.error("日记审核异常，保持待审 diaryId={}", diaryId, ex);
        }
    }

    @FunctionalInterface
    private interface SegmentWriter {
        boolean write(long diaryId, String status, String reason, long now);
    }

    /**
     * 审一段文本并回填。
     *
     * <p>{@code PENDING} 不写：待审就是当前状态，写一次反而可能把"新一轮编辑已经打回 auditing"
     * 的记录盖成更旧的状态。
     *
     * <p>标题和正文分开送审（而不是拼成一段），是为了让驳回结论能落到具体哪一段上——
     * 拼在一起审，用户只知道"这段内容有问题"，还得自己找是哪句。
     */
    private void applyText(SegmentWriter writer, String title, String text, String openid,
                           long diaryId, String label) {
        AuditPort.Result result = audit.judge(openid, title, text);
        if (result.verdict() == AuditPort.Verdict.PENDING) {
            log.info("{}审核未出结果，保持待审 diaryId={}", label, diaryId);
            return;
        }
        String status = statusOf(result);
        if (!writer.write(diaryId, status, result.reason(), clock.millis())) {
            // 正常竞态：审核期间用户又改了一次，这一轮结果已经过期
            log.info("{}审核结果已过期（期间被编辑过） diaryId={} status={}", label, diaryId, status);
        }
    }

    /**
     * 审一张图：按 fileId 读回字节再送审。
     *
     * <p>读盘失败（孤儿清理刚好把它删了）只记一条日志，不能让整条日记的审核中断——
     * 一张图审不了，其他内容该有结论还是要给结论。
     */
    private void auditOneImage(long fileId, String openid, long diaryId) {
        Optional<FileAssetView> asset = files.findAsset(fileId);
        if (asset.isEmpty()) {
            return;
        }
        FileAssetView view = asset.get();
        try {
            byte[] content = storage.read(view.path());
            AuditPort.Result result = audit.judgeImage(content, view.mime(), openid);
            if (result.verdict() == AuditPort.Verdict.PENDING) {
                log.info("图片审核未出结果，保持待审 diaryId={} fileId={}", diaryId, fileId);
                return;
            }
            files.markImageAudit(fileId, statusOf(result), result.reason());
        } catch (UncheckedIOException ex) {
            log.warn("图片读取失败，跳过审核 diaryId={} fileId={} path={}",
                    diaryId, fileId, view.path());
        }
    }

    private void runComment(long commentId, long authorUserId, String text) {
        try {
            AuditPort.Result result = audit.judge(subjects.openidOf(authorUserId), null, text);
            if (result.verdict() == AuditPort.Verdict.PENDING) {
                log.info("评论审核未出结果，保持待审 commentId={}", commentId);
                return;
            }
            // 评论只有两态：通过即 normal（可见），驳回即 reject（仅作者可见）
            String status = result.passed() ? "normal" : "reject";
            if (!interactions.markCommentAudit(commentId, status, result.reason())) {
                log.info("评论审核结果已过期（期间被删） commentId={}", commentId);
            }
        } catch (RuntimeException ex) {
            log.error("评论审核异常，保持待审 commentId={}", commentId, ex);
        }
    }

    private static String statusOf(AuditPort.Result result) {
        return result.passed() ? "pass" : "reject";
    }
}
