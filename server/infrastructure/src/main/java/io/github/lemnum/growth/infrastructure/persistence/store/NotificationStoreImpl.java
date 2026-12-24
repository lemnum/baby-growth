package io.github.lemnum.growth.infrastructure.persistence.store;

import io.github.lemnum.growth.application.notification.ClientContext;
import io.github.lemnum.growth.application.notification.NotificationScene;
import io.github.lemnum.growth.application.port.NotificationStore;
import io.github.lemnum.growth.infrastructure.persistence.mapper.NotificationMapper;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/** {@link NotificationStore} 的 MyBatis 实现。所有 CAS / upsert 在 SQL 层完成。 */
@Component
public class NotificationStoreImpl implements NotificationStore {

    private static final String CHANNEL_MINIAPP = "miniapp_subscribe";
    private static final String WATERMARK_KEY = "notification.digest.last_at";

    private final NotificationMapper mapper;

    public NotificationStoreImpl(NotificationMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public void setPreference(long userId, NotificationScene scene, String channel,
                              boolean enabled, long now) {
        mapper.upsertPreference(userId, scene.key(), channel, enabled ? 1 : 0, now);
    }

    @Override
    public List<PreferenceRow> preferences(long userId, String channel) {
        List<Map<String, Object>> rows = mapper.listPreferences(userId, channel);
        List<PreferenceRow> result = new ArrayList<>();
        for (Map<String, Object> row : rows) {
            NotificationScene scene = NotificationScene.fromKey(str(row.get("sceneKey")));
            if (scene == null) {
                continue;
            }
            result.add(new PreferenceRow(scene, num(row.get("enabled")) == 1,
                    num(row.get("remaining")), num(row.get("grantedTotal")),
                    num(row.get("consumedTotal"))));
        }
        return result;
    }

    @Override
    public int grant(long userId, NotificationScene scene, String channel, int max, long now) {
        mapper.grantQuota(userId, scene.key(), channel, max, now);
        Integer remaining = mapper.remainingOf(userId, scene.key(), channel);
        return remaining == null ? 0 : remaining;
    }

    @Override
    public boolean tryReserve(long userId, NotificationScene scene, String channel,
                              String dedupeKey, ClientContext context, long now) {
        // 先占坑，再扣配额。扣失败要删坑位，避免"没扣到次数却占了坑"导致永久跳过。
        int reserved = mapper.reserveDelivery(userId, scene.key(), channel, dedupeKey,
                context.platformValue(), context.envValue(), context.version(), now);
        if (reserved == 0) {
            return false;
        }
        int consumed = mapper.consumeQuota(userId, scene.key(), channel, now);
        if (consumed == 0) {
            mapper.releaseDelivery(dedupeKey);
            return false;
        }
        return true;
    }

    @Override
    public void refund(long userId, NotificationScene scene, String channel,
                       String dedupeKey, long now) {
        mapper.refundQuota(userId, scene.key(), channel, 50, now);
        mapper.releaseDelivery(dedupeKey);
    }

    @Override
    public void touchBinding(long userId, String channel, String externalRef,
                             ClientContext context, long now) {
        mapper.upsertBinding(userId, channel, externalRef == null ? "" : externalRef,
                context.platformValue(), context.envValue(), context.version(), now);
    }

    @Override
    public void markGrantedContext(long userId, String channel, ClientContext context, long now) {
        mapper.ensureBinding(userId, channel, now);
        // 授权时把 openid 落到 binding：没有它，后续异步发送找不到接收人。
        // openid 来自登录身份表（appid_openid），与 binding 分开存避免把凭据写进日志/响应。
        String openid = mapper.openidOf(userId);
        if (openid != null && !openid.isBlank()) {
            mapper.upsertBinding(userId, channel, openid,
                    context.platformValue(), context.envValue(), context.version(), now);
        }
        mapper.markGranted(userId, channel, context.envValue(), context.platformValue(), now);
    }

    @Override
    public BindingRow binding(long userId, String channel) {
        Map<String, Object> row = mapper.bindingRow(userId, channel);
        if (row == null) {
            return null;
        }
        return new BindingRow(str(row.get("externalRef")),
                ClientContext.ClientPlatform.parse(str(row.get("platform"))),
                ClientContext.AppEnv.parse(str(row.get("env"))),
                str(row.get("version")));
    }

    @Override
    public void logDelivery(DeliveryLog log) {
        ClientContext context = log.context();
        mapper.settleDelivery(log.dedupeKey(), log.resultCode(), log.rawCode());
    }

    @Override
    public Long digestWatermark() {
        String value = mapper.watermark(WATERMARK_KEY);
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return Long.parseLong(value.trim());
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    @Override
    public void setDigestWatermark(long value, long now) {
        mapper.upsertWatermark(WATERMARK_KEY, String.valueOf(value), now);
    }

    @Override
    public List<Long> activeFamilyMemberIds(long familyId, long excludeUserId) {
        return mapper.activeFamilyMemberIds(familyId, excludeUserId);
    }

    @Override
    public List<InteractionCount> interactionCountsSince(long since, long now) {
        List<Map<String, Object>> rows = mapper.interactionCountsSince(since, now);
        List<InteractionCount> result = new ArrayList<>();
        for (Map<String, Object> row : rows) {
            Object author = row.get("authorUserId");
            Long diaryId = row.get("sampleDiaryId") == null ? null
                    : Long.parseLong(String.valueOf(row.get("sampleDiaryId")));
            Long familyId = row.get("sampleFamilyId") == null ? null
                    : Long.parseLong(String.valueOf(row.get("sampleFamilyId")));
            result.add(new InteractionCount(
                    author == null ? 0L : num(author),
                    num(row.get("likes")), num(row.get("comments")),
                    diaryId, str(row.get("sampleDiaryTitle")), familyId));
        }
        return result;
    }

    @Override
    public boolean preferenceEnabled(long userId, NotificationScene scene, String channel) {
        Integer enabled = mapper.preferenceEnabled(userId, scene.key(), channel);
        return enabled != null && enabled == 1;
    }

    @Override
    public PublishedDiary diaryForNotification(long diaryId) {
        Map<String, Object> row = mapper.diaryForNotification(diaryId);
        if (row == null) {
            return null;
        }
        return new PublishedDiary(
                num(row.get("diaryId")), num(row.get("familyId")),
                num(row.get("authorUserId")), str(row.get("authorName")),
                str(row.get("childName")), str(row.get("title")), str(row.get("auditStatus")));
    }

    @Override
    public List<PendingVaccination> pendingVaccinations() {
        List<Map<String, Object>> rows = mapper.pendingVaccinations();
        List<PendingVaccination> result = new ArrayList<>();
        for (Map<String, Object> row : rows) {
            result.add(new PendingVaccination(
                    num(row.get("itemId")), num(row.get("familyId")), num(row.get("childId")),
                    str(row.get("childName")), str(row.get("childBirthday")),
                    str(row.get("vaccineName")), num(row.get("doseNo")),
                    row.get("doseTotal") == null ? null : num(row.get("doseTotal")),
                    str(row.get("plannedOn")), num(row.get("offsetDays")),
                    row.get("doseAgeMonth") == null ? null : num(row.get("doseAgeMonth"))));
        }
        return result;
    }

    private static String str(Object v) {
        return v == null ? null : String.valueOf(v);
    }

    private static int num(Object v) {
        if (v == null) {
            return 0;
        }
        if (v instanceof Number n) {
            return n.intValue();
        }
        return Integer.parseInt(String.valueOf(v));
    }
}
