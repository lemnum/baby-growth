package io.github.lemnum.growth.application.notification;

import io.github.lemnum.growth.application.port.NotificationSender;
import io.github.lemnum.growth.application.port.NotificationStore;
import io.github.lemnum.growth.application.port.NotificationStore.PendingVaccination;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * 链路 C：宝宝明天要接种的疫苗，提前一天早上 8 点推给家庭活跃成员。
 *
 * <p><b>口径与接种表完全同源</b>：计划日不落库，按「{@code planned_on} 非空用它，
 * 否则 {@code birthday + 月龄 + offset_days}」派生（与 VaccinationService.plannedOnOf 一致），
 * 只取 {@code status=pending} 且计划日正好等于明天的行。已接种 / 标记不接种 / 未定日子的都不会推。
 *
 * <p><b>聚合粒度是「人 × 宝宝 × 明天」</b>：同一个宝宝明天有多针时合成一条，
 * 既省微信一次性订阅次数，也不会让家长被连弹好几张卡片；多个宝宝则各推一条，
 * 因为卡片要写清是哪个宝宝。幂等键同此粒度，同一天重跑不会重复打扰。
 *
 * <p>接收人过滤与互动汇总一致：活跃家庭成员 → 开关已开 → 有 openid → 有配额；
 * 任何一道不过只跳过这个人，不阻塞其他接收人。
 */
@Service
public class VaccinationReminderNotifier {

    private static final Logger log = LoggerFactory.getLogger(VaccinationReminderNotifier.class);
    private static final DateTimeFormatter HUMAN_DATE_FMT = DateTimeFormatter.ofPattern("MM月dd日");

    private final NotificationStore store;
    private final NotificationDeliveryService delivery;
    private final Clock clock;
    /** 与日记 / 相册同一项本地时区配置：Clock 是 UTC，"明天"必须按本地日期算 */
    private final ZoneOffset zoneOffset;

    public VaccinationReminderNotifier(NotificationStore store, NotificationDeliveryService delivery,
                                       Clock clock,
                                       @Value("${app.album.tz-offset-minutes:480}") int tzOffsetMinutes) {
        if (tzOffsetMinutes < -18 * 60 || tzOffsetMinutes > 18 * 60) {
            throw new IllegalArgumentException(
                    "app.album.tz-offset-minutes 超出 ±18 小时：" + tzOffsetMinutes);
        }
        this.store = store;
        this.delivery = delivery;
        this.clock = clock;
        this.zoneOffset = ZoneOffset.ofTotalSeconds(tzOffsetMinutes * 60);
    }

    /** @return 成功投递的条数；明天没有待接种项时直接返回 0。 */
    public int run() {
        LocalDate tomorrow = LocalDate.now(clock.withZone(zoneOffset)).plusDays(1);
        String targetDate = tomorrow.toString();
        String channel = NotificationSender.CHANNEL_MINIAPP;

        // familyId -> childId -> 明天要打的剂次；TreeMap 让处理顺序稳定，便于排障
        Map<Long, Map<Long, List<PendingVaccination>>> due = new TreeMap<>();
        for (PendingVaccination row : store.pendingVaccinations()) {
            LocalDate planned = plannedOnOf(row);
            if (planned != null && targetDate.equals(planned.toString())) {
                due.computeIfAbsent(row.familyId(), k -> new TreeMap<>())
                        .computeIfAbsent(row.childId(), k -> new ArrayList<>())
                        .add(row);
            }
        }
        if (due.isEmpty()) {
            return 0;
        }

        int sent = 0;
        for (Map.Entry<Long, Map<Long, List<PendingVaccination>>> familyEntry : due.entrySet()) {
            long familyId = familyEntry.getKey();
            // 接种提醒没有"作者"：excludeUserId 传一个不可能的负数，取家庭全部活跃成员
            List<Long> members = store.activeFamilyMemberIds(familyId, -1L);
            for (long userId : members) {
                if (!store.preferenceEnabled(userId, NotificationScene.VACCINATION_REMINDER, channel)) {
                    continue;
                }
                NotificationStore.BindingRow binding = store.binding(userId, channel);
                if (binding == null || binding.externalRef() == null || binding.externalRef().isBlank()) {
                    log.info("疫苗接种提醒跳过：接收人无 openid userId={} familyId={}", userId, familyId);
                    continue;
                }
                ClientContext context = new ClientContext(binding.platform(), binding.env(), binding.version());
                if (binding.platform() == null || binding.env() == null) {
                    context = ClientContext.fallback();
                }
                for (Map.Entry<Long, List<PendingVaccination>> childEntry : familyEntry.getValue().entrySet()) {
                    long childId = childEntry.getKey();
                    List<PendingVaccination> doses = childEntry.getValue();
                    Map<String, String> payload = payloadOf(doses, tomorrow, targetDate);
                    String dedupeKey = "vaccination_reminder:" + userId + ":" + childId + ":" + targetDate;
                    if (delivery.deliver(userId, familyId, doses.get(0).itemId(),
                            NotificationScene.VACCINATION_REMINDER,
                            binding.externalRef(), payload, context, dedupeKey)) {
                        sent++;
                    }
                }
            }
        }
        return sent;
    }

    /**
     * 供「疫苗倒计时提醒」模板使用：宝宝名+疫苗名 / 接种日期 / 还剩天数 / 温馨提示
     * （微信 thing 类型上限 20 字，vaccineNames 已截断；多个宝宝不会混进一条）。
     */
    private static Map<String, String> payloadOf(List<PendingVaccination> doses,
                                                 LocalDate tomorrow, String targetDate) {
        String childName = doses.get(0).childName();
        String baby = childName == null || childName.isBlank() ? "宝宝" : childName.trim();
        List<String> titles = new ArrayList<>(doses.size());
        for (PendingVaccination dose : doses) {
            String name = dose.vaccineName() == null || dose.vaccineName().isBlank()
                    ? "疫苗" : dose.vaccineName().trim();
            titles.add(name + " 第" + dose.doseNo() + "剂");
        }
        Map<String, String> payload = new java.util.HashMap<>();
        payload.put("childName", truncate(baby, 20));
        payload.put("vaccineNames", truncate(String.join("、", titles), 20));
        payload.put("doseDate", "明天 " + tomorrow.format(HUMAN_DATE_FMT));
        // time 类型字段：只给日期（yyyy-MM-dd），不编造接种时刻；早上 8 点是提醒时间，不是门诊时间
        payload.put("occurredAt", targetDate);
        payload.put("remark", "明天接种，记得带接种证");
        payload.put("familyId", String.valueOf(doses.get(0).familyId()));
        payload.put("childId", String.valueOf(doses.get(0).childId()));
        payload.put("focusId", String.valueOf(doses.get(0).itemId()));
        return payload;
    }

    /** 计划日：{@code planned_on} 非空用它，否则 {@code birthday + 月龄 + offset_days}。 */
    private static LocalDate plannedOnOf(PendingVaccination row) {
        if (row.plannedOn() != null && !row.plannedOn().isBlank()) {
            return parseDateOrNull(row.plannedOn());
        }
        if (row.childBirthday() == null || row.doseAgeMonth() == null) {
            return null;
        }
        LocalDate born = parseDateOrNull(row.childBirthday());
        return born == null ? null : born.plusMonths(row.doseAgeMonth()).plusDays(row.offsetDays());
    }

    private static LocalDate parseDateOrNull(String raw) {
        try {
            return LocalDate.parse(raw);
        } catch (DateTimeParseException | NullPointerException ex) {
            log.warn("疫苗计划日解析失败，跳过该行：{}", raw);
            return null;
        }
    }

    private static String truncate(String s, int max) {
        if (s == null) {
            return "";
        }
        String oneLine = s.replaceAll("[\\r\\n\\t]", " ").trim();
        return oneLine.length() <= max ? oneLine : oneLine.substring(0, max);
    }
}
