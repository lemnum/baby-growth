package com.babygrowth.application.port;

import com.babygrowth.application.model.Views.DiaryCard;
import java.util.List;

/** 内容域出站端口。本期只有日记，评论/点赞表已建但代码在下一轮补。 */
public interface DiaryStore {

    /**
     * 写入日记，返回主键。
     *
     * @param familyId 必须由 {@code child.family_id} 推导，不能信前端传的值
     */
    long createDiary(long familyId, long childId, long authorMemberId, long authorUserId,
                     String title, String textContent, int imageCount, long postTime,
                     String auditStatus, long now);

    /**
     * 时间轴游标分页。
     *
     * <p>用 {@code (post_time, id)} 而不是 OFFSET：补录会插队，OFFSET 必然重复或漏记录。
     * {@code cursorTime}/{@code cursorId} 为 null 表示第一页。
     *
     * <p>可见性：{@code audit_status='pass'} 或作者本人（审核中的帖子自己能看到）。
     */
    List<DiaryCard> pageTimeline(long childId, long viewerUserId,
                                 Long cursorTime, Long cursorId, int limit);
}
