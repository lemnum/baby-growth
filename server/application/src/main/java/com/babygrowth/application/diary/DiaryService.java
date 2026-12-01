package com.babygrowth.application.diary;

import com.babygrowth.application.error.BizException;
import com.babygrowth.application.family.FamilyService;
import com.babygrowth.application.model.Views.ChildView;
import com.babygrowth.application.model.Views.DiaryCard;
import com.babygrowth.application.model.Views.MemberView;
import com.babygrowth.application.port.DiaryStore;
import com.babygrowth.application.port.IdempotencyStore;
import java.time.Clock;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 成长日记用例：发布与时间轴。
 *
 * <p>三条不能动的规则：
 * <ol>
 *   <li>{@code family_id} 由 {@code child.family_id} 推导，绝不接受前端各传一个（否则能把日记发到别人家孩子名下）</li>
 *   <li>日记不对外：所有读取都先过家庭成员校验，URL 里出现 diary_id 也要再校验一次</li>
 *   <li>发布必须幂等：同一个 {@code requestId} 只出一条日记（弱网连点是真实场景，不是理论问题）</li>
 * </ol>
 *
 * <p><b>为什么发布不用 {@code @Transactional} 而用 {@link TransactionTemplate}</b>：
 * 幂等要做"先查 → 事务内写 → 撞唯一键再查"，catch 必须发生在事务边界之外。注解式事务在方法抛异常时
 * 整笔回滚且没有可插入的收尾逻辑，所以这里外层编排、内层编程式事务。
 */
@Service
public class DiaryService {

    private static final Logger log = LoggerFactory.getLogger(DiaryService.class);

    /** 单页上限：前端上拉一屏 10 条足够，硬上限防止 pageSize=999999 扫库。 */
    private static final int MAX_PAGE_SIZE = 50;
    private static final int DEFAULT_PAGE_SIZE = 10;
    private static final int MAX_IMAGES = 9;
    private static final int MAX_TITLE = 60;
    private static final int MAX_TEXT = 2000;

    /** 幂等键的作用域：唯一键是 (user_id, idem_key)，endpoint 只作记录，不进索引。 */
    private static final String ENDPOINT_POST = "POST:/api/families/{familyId}/diaries";
    private static final long IDEM_TTL_MILLIS = 24 * 3600_000L;
    private static final Pattern REQUEST_ID = Pattern.compile("^[A-Za-z0-9_-]{8,64}$");

    private final DiaryStore diaries;
    private final IdempotencyStore idempotency;
    private final FamilyService familyService;
    private final TransactionTemplate tx;
    private final Clock clock;

    public DiaryService(DiaryStore diaries, IdempotencyStore idempotency,
                        FamilyService familyService, TransactionTemplate tx, Clock clock) {
        this.diaries = diaries;
        this.idempotency = idempotency;
        this.familyService = familyService;
        this.tx = tx;
        this.clock = clock;
    }

    /**
     * 发布日记（幂等）。
     *
     * <p>{@code postTime} 允许早于当前时间（补录），为空则取当前时间。
     * 业务时间与创建时间分两列存，混用会让补录彻底打乱时间线。
     *
     * @param requestId 客户端生成的幂等键；空表示不做幂等保护（仅兼容老客户端）
     * @return 日记 ID；同一 {@code requestId} 重复提交返回首次的 ID
     */
    public long post(long userId, long familyId, long childId, String title, String text,
                     int imageCount, Long postTime, String requestId) {
        String idemKey = normalizeRequestId(requestId);

        // 快路径：绝大多数重试走这里（用户点"重试"、前端自动重发），一次读、零写入
        if (idemKey != null) {
            Optional<Long> done = findIdempotent(userId, idemKey);
            if (done.isPresent()) {
                log.debug("幂等命中 userId={} requestId={} diaryId={}", userId, idemKey, done.get());
                return done.get();
            }
        }

        try {
            Long diaryId = tx.execute(status -> doPost(userId, familyId, childId, title, text,
                    imageCount, postTime, idemKey));
            return diaryId == null ? 0L : diaryId;
        } catch (DuplicateRequestException ex) {
            // 事务已回滚（那条重复的日记没落库）。回查拿到并发请求写入的结果直接返回，
            // 前端仍然只看到一个 diaryId；查不到说明对方还在处理，让它稍后重试。
            Optional<Long> done = findIdempotent(userId, ex.requestId);
            if (done.isPresent()) {
                log.info("重复提交命中唯一键，返回首次结果 userId={} requestId={} diaryId={}",
                        userId, ex.requestId, done.get());
                return done.get();
            }
            throw BizException.conflict(5002, "请求正在处理，请稍后再试");
        }
    }

    /** 事务内逻辑：鉴权 → 校验 → 写日记 → 记幂等键（最后一条，撞键即整笔回滚）。 */
    private long doPost(long userId, long familyId, long childId, String title, String text,
                        int imageCount, Long postTime, String idemKey) {
        MemberView member = familyService.requireMember(familyId, userId, true);
        ChildView child = familyService.requireChild(familyId, childId);
        if (!familyService.switchAllows(familyId, member, "diary.post")) {
            throw BizException.forbidden(3007, "创建者已关闭发日记权限");
        }

        String normalizedTitle = trimToNull(title);
        String normalizedText = trimToNull(text);
        if (normalizedTitle == null && normalizedText == null && imageCount == 0) {
            throw BizException.badRequest(1008, "标题、正文、图片至少填一项");
        }
        if (normalizedTitle != null && normalizedTitle.length() > MAX_TITLE) {
            throw BizException.badRequest(1009, "标题最多 " + MAX_TITLE + " 个字");
        }
        if (normalizedText != null && normalizedText.length() > MAX_TEXT) {
            throw BizException.badRequest(1010, "正文最多 " + MAX_TEXT + " 个字");
        }
        if (imageCount < 0 || imageCount > MAX_IMAGES) {
            throw BizException.badRequest(1011, "最多上传 " + MAX_IMAGES + " 张图片");
        }

        long now = clock.millis();
        long effectivePostTime = postTime == null || postTime <= 0 ? now : postTime;
        if (effectivePostTime > now) {
            throw BizException.badRequest(1012, "发布时间不能晚于当前时间");
        }

        // 内容审核本期是桩：真实实现接腾讯云文本/图片审核，四态（提交中/成功/失败/超时转异步）
        // 见 03 §四态。表已支持 auditing 中间态，这里直接置 pass 以便跑通闭环。
        String auditStatus = "pass";

        long diaryId = diaries.createDiary(child.familyId(), child.id(), member.id(), userId,
                normalizedTitle, normalizedText, imageCount, effectivePostTime, auditStatus, now);

        if (idemKey != null) {
            // 放最后：撞唯一索引时前面写的 diary 随事务回滚，不会留下孤儿日记
            boolean saved = idempotency.saveResult(userId, idemKey, ENDPOINT_POST,
                    Long.toString(diaryId), now, now + IDEM_TTL_MILLIS);
            if (!saved) {
                throw new DuplicateRequestException(idemKey);
            }
        }
        return diaryId;
    }

    /** 事务内用来"主动回滚"的信号：同一个 requestId 在这笔提交之前已被写入。 */
    private static final class DuplicateRequestException extends RuntimeException {

        private final transient String requestId;

        DuplicateRequestException(String requestId) {
            super("duplicate requestId: " + requestId, null, false, false);
            this.requestId = requestId;
        }
    }

    /**
     * 时间轴分页（游标，不用 OFFSET）。
     *
     * <p>{@code cursorTime}/{@code cursorId} 为 null 取第一页；返回不足 limit 条表示到底了。
     */
    public List<DiaryCard> timeline(long userId, long familyId, long childId,
                                    Long cursorTime, Long cursorId, Integer limit) {
        familyService.requireMember(familyId, userId, false);
        familyService.requireChild(familyId, childId);

        int size = limit == null || limit <= 0 ? DEFAULT_PAGE_SIZE : Math.min(limit, MAX_PAGE_SIZE);
        return diaries.pageTimeline(childId, userId, cursorTime, cursorId, size);
    }

    /** 空/空白视为"没传"（不做幂等）；格式非法直接 400，不要静默降级。 */
    private static String normalizeRequestId(String requestId) {
        if (requestId == null || requestId.isBlank()) {
            return null;
        }
        String value = requestId.trim();
        if (!REQUEST_ID.matcher(value).matches()) {
            throw BizException.badRequest(1013, "requestId 需为 8-64 位字母、数字、下划线或横线");
        }
        return value;
    }

    private Optional<Long> findIdempotent(long userId, String idemKey) {
        return idempotency.findResult(userId, idemKey, clock.millis())
                .flatMap(DiaryService::parseDiaryId);
    }

    private static Optional<Long> parseDiaryId(String result) {
        try {
            return Optional.of(Long.parseLong(result.trim()));
        } catch (NumberFormatException ex) {
            log.warn("幂等记录的结果不是 diaryId：{}", result);
            return Optional.empty();
        }
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
