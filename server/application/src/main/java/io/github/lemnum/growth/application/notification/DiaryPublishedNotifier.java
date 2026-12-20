package io.github.lemnum.growth.application.notification;

import io.github.lemnum.growth.application.port.NotificationSender;
import io.github.lemnum.growth.application.port.NotificationStore;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * 链路 A：新日记审核通过后，即时推给家庭其他成员。
 *
 * <p><b>触发点必须在审核回填 pass 之后</b>，不能挂在发布接口：发布那一刻日记还是
 * {@code auditing}，可能最终被驳回——推一条用户点进去看不到的内容，比不推更糟。
 *
 * <p>接收人五道过滤：非作者、活跃成员、开关已开、有 openid、有配额；
 * 任何一道不过只跳过这个人，不阻塞其他接收人。
 */
@Service
public class DiaryPublishedNotifier {

    private static final Logger log = LoggerFactory.getLogger(DiaryPublishedNotifier.class);
    private static final DateTimeFormatter TIME_FMT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final NotificationStore store;
    private final NotificationDeliveryService delivery;
    private final Clock clock;

    public DiaryPublishedNotifier(NotificationStore store, NotificationDeliveryService delivery,
                                  Clock clock) {
        this.store = store;
        this.delivery = delivery;
        this.clock = clock;
    }

    /**
     * 由 AuditDispatcher 在 refreshAudit 之后调用。内部再次确认 audit_status=pass，
     * 避免审核回填重试 / 驳回后残留调用把不可见内容推出去。
     */
    public int onDiaryReviewed(long diaryId) {
        NotificationStore.PublishedDiary diary = store.diaryForNotification(diaryId);
        if (diary == null || !"pass".equals(diary.auditStatus())) {
            return 0;
        }
        return notifyFamily(diary.diaryId(), diary.familyId(), diary.authorUserId(),
                diary.authorName(), diary.childName(), diary.title());
    }

    /** 返回成功投递的人数。 */
    public int notifyFamily(long diaryId, long familyId, long authorUserId,
                            String authorName, String childName, String title) {
        String channel = NotificationSender.CHANNEL_MINIAPP;
        List<Long> members = store.activeFamilyMemberIds(familyId, authorUserId);
        int sent = 0;
        for (long userId : members) {
            if (!store.preferenceEnabled(userId, NotificationScene.DIARY_PUBLISHED, channel)) {
                continue;
            }
            NotificationStore.BindingRow binding = store.binding(userId, channel);
            if (binding == null || binding.externalRef() == null || binding.externalRef().isBlank()) {
                log.info("新日记通知跳过：接收人无 openid userId={} diaryId={}", userId, diaryId);
                continue;
            }
            // 用户最近活跃上下文决定消息跳哪个版本；缺记录回退 prod
            ClientContext context = new ClientContext(binding.platform(), binding.env(), binding.version());
            if (binding.platform() == null || binding.env() == null) {
                context = ClientContext.fallback();
            }

            Map<String, String> payload = new HashMap<>();
            // 对应模板「新日志提醒」：日志作者 / 日志内容 / 发布时间 / 备注
            // authorName 由存储层按「家庭称谓 → 昵称」算好；这里只在两者都没有时兜底"家人"
            String baby = childName == null || childName.isBlank() ? "宝宝" : childName.trim();
            String author = authorName == null || authorName.isBlank() ? "家人" : authorName.trim();
            String content = title == null || title.isBlank()
                    ? baby + "的新日记"
                    : baby + "：" + title.trim();
            payload.put("authorName", truncate(author, 20));
            payload.put("content", truncate(content, 20));
            payload.put("occurredAt", LocalDateTime.ofInstant(
                    Instant.ofEpochMilli(clock.millis()), ZoneId.systemDefault()).format(TIME_FMT));
            payload.put("remark", "点击查看");
            // 点击卡片跳日记详情页（适配器据此拼 page 路径）；不带渠道概念，只给定位参数
            payload.put("familyId", String.valueOf(familyId));
            payload.put("diaryId", String.valueOf(diaryId));

            String dedupeKey = "diary_published:" + diaryId + ":" + userId + ":" + channel;
            if (delivery.deliver(userId, familyId, diaryId, NotificationScene.DIARY_PUBLISHED,
                    binding.externalRef(), payload, context, dedupeKey)) {
                sent++;
            }
        }
        return sent;
    }

    /** 微信 thing 类型上限 20 字，超长截断；不换行、不留省略号占位以免超长。 */
    private static String truncate(String s, int max) {
        if (s == null) {
            return "";
        }
        String oneLine = s.replaceAll("[\\r\\n\\t]", " ").trim();
        return oneLine.length() <= max ? oneLine : oneLine.substring(0, max);
    }
}
