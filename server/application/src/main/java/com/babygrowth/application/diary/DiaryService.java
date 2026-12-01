package com.babygrowth.application.diary;

import com.babygrowth.application.error.BizException;
import com.babygrowth.application.family.FamilyService;
import com.babygrowth.application.model.Views.ChildView;
import com.babygrowth.application.model.Views.DiaryCard;
import com.babygrowth.application.model.Views.MemberView;
import com.babygrowth.application.port.DiaryStore;
import java.time.Clock;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 成长日记用例：发布与时间轴。
 *
 * <p>两条不能动的规则：
 * <ol>
 *   <li>{@code family_id} 由 {@code child.family_id} 推导，绝不接受前端各传一个（否则能把日记发到别人家孩子名下）</li>
 *   <li>日记不对外：所有读取都先过家庭成员校验，URL 里出现 diary_id 也要再校验一次</li>
 * </ol>
 */
@Service
public class DiaryService {

    /** 单页上限：前端上拉一屏 10 条足够，硬上限防止 pageSize=999999 扫库。 */
    private static final int MAX_PAGE_SIZE = 50;
    private static final int DEFAULT_PAGE_SIZE = 10;
    private static final int MAX_IMAGES = 9;
    private static final int MAX_TITLE = 60;
    private static final int MAX_TEXT = 2000;

    private final DiaryStore diaries;
    private final FamilyService familyService;
    private final Clock clock;

    public DiaryService(DiaryStore diaries, FamilyService familyService, Clock clock) {
        this.diaries = diaries;
        this.familyService = familyService;
        this.clock = clock;
    }

    /**
     * 发布日记。
     *
     * <p>{@code postTime} 允许早于当前时间（补录），为空则取当前时间。
     * 业务时间与创建时间分两列存，混用会让补录彻底打乱时间线。
     */
    @Transactional
    public long post(long userId, long familyId, long childId, String title, String text,
                     int imageCount, Long postTime) {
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

        return diaries.createDiary(child.familyId(), child.id(), member.id(), userId,
                normalizedTitle, normalizedText, imageCount, effectivePostTime, auditStatus, now);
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

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
