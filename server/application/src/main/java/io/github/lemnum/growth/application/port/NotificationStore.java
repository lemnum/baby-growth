package io.github.lemnum.growth.application.port;

import io.github.lemnum.growth.application.notification.ClientContext;
import io.github.lemnum.growth.application.notification.NotificationScene;
import java.util.List;

/**
 * 通知域持久化端口：偏好、配额、渠道绑定、发送日志、幂等坑位。
 *
 * <p>为什么是一个端口而不是拆成四个 Store：这几张表的写经常要在一个事务里一起发生
 * （授权 = 记配额 + 更新绑定；发送 = 占坑 + 扣配额 + 记日志）。拆开就得在用例层
 * 协调多个端口的事务边界，而 SQLite 只有一个写锁——分开毫无收益，只会把一致性风险外溢。
 *
 * <p>所有写操作的并发控制都在 SQL 层用 CAS / INSERT OR IGNORE 完成，调用方看返回值判定成败。
 */
public interface NotificationStore {

    // ----- 偏好（用户意愿，可反复改） -----

    /** 设置开关；只改 enabled，不碰配额。 */
    void setPreference(long userId, NotificationScene scene, String channel, boolean enabled, long now);

    /** 读取某用户全部偏好（含每个场景的配额快照）。 */
    List<PreferenceRow> preferences(long userId, String channel);

    record PreferenceRow(NotificationScene scene, boolean enabled, int remaining,
                         int grantedTotal, int consumedTotal) {
    }

    // ----- 授权配额（credit 型渠道） -----

    /** 授权成功 +1，封顶 max；返回加完后的剩余次数。 */
    int grant(long userId, NotificationScene scene, String channel, int max, long now);

    /**
     * 占坑 + 扣配额：同一个 dedupeKey 只能成功一次。
     *
     * @return true 表示抢到坑位并成功扣减 1 次，可以发送；false 表示已发过或次数不足
     */
    boolean tryReserve(long userId, NotificationScene scene, String channel,
                       String dedupeKey, ClientContext context, long now);

    /** 发送失败回补：remaining +1（封顶 50）并删掉坑位，让下一轮能重试。 */
    void refund(long userId, NotificationScene scene, String channel, String dedupeKey, long now);

    // ----- 渠道绑定（最近一次客户端上下文，异步发送的路由依据） -----

    /** 每次请求轻量 upsert 最近上下文；不碰授权/配额。 */
    void touchBinding(long userId, String channel, String externalRef, ClientContext context, long now);

    /** 授权时刻的上下文快照，单独落库，不被后续请求覆盖。 */
    void markGrantedContext(long userId, String channel, ClientContext context, long now);

    /** 读取某用户某渠道的最近绑定；无记录返回 null。 */
    BindingRow binding(long userId, String channel);

    record BindingRow(String externalRef, ClientContext.ClientPlatform platform,
                      ClientContext.AppEnv env, String version) {
    }

    // ----- 发送日志 -----

    void logDelivery(DeliveryLog log);

    /**
     * 发送日志。
     *
     * @param rawCode 适配器原始错误码（微信 errcode / push 系统码），只用于排障
     */
    record DeliveryLog(long userId, Long familyId, Long bizId, NotificationScene scene,
                       String channel, String dedupeKey, ClientContext context,
                       String resultCode, String rawCode, long now) {
    }

    /** 读取聚合水位；无记录返回 null。 */
    Long digestWatermark();

    /** 推进聚合水位（失败用户由用例控制不推进）。 */
    void setDigestWatermark(long value, long now);

    // ----- 链路查询（读现有业务表，不新建事件表） -----

    /**
     * 家庭活跃成员 userId（排除 author）。只算状态为 active 的成员，
     * 停用的不再收到通知——与成员页口径一致。
     */
    List<Long> activeFamilyMemberIds(long familyId, long excludeUserId);

    /**
     * 聚合窗口内某用户"自己的日记"收到的互动计数。
     *
     * <p>过滤全在 SQL：赞只算 deleted_seq=0，评论只算 status=normal，
     * 排除作者自己互动自己，日记只算 audit_status=pass。
     *
     * @return key=日记作者的 userId，value=该窗口内的（赞数+评论数）
     */
    List<InteractionCount> interactionCountsSince(long since, long now);

    record InteractionCount(long authorUserId, int likes, int comments, Long sampleDiaryId,
                            String sampleDiaryTitle, Long sampleFamilyId) {
        public int total() {
            return likes + comments;
        }
    }

    /** 某用户在某场景是否开启了开关（默认关闭）。 */
    boolean preferenceEnabled(long userId, NotificationScene scene, String channel);

    /**
     * 发布通知所需的日记快照；不存在或已删除返回 null。
     *
     * <p>{@code authorName} 是通知里展示的作者称呼：家庭称谓（妈妈）优先，没设才回落
     * 账号昵称，都没有是空串（调用方兜底"家人"）。与日记详情/评论的显示顺序一致。
     */
    PublishedDiary diaryForNotification(long diaryId);

    record PublishedDiary(long diaryId, long familyId, long authorUserId, String authorName,
                          String childName, String title, String auditStatus) {
    }

    /**
     * 全部未删、未接种（pending）的疫苗行，含算计划日所需的生日与月龄。
     *
     * <p>计划日不落库：由用例层按「{@code planned_on} 非空用它，否则
     * {@code birthday + doseAgeMonth + offsetDays}」派生，与 VaccinationService 完全同一口径。
     * 数据量是一个家庭几十行，扫全表比在 SQL 里复刻 Java 的 LocalDate.plusMonths 更安全；
     * 后者在 1 月 31 日 + 1 月这类钳位日期上容易和接种表显示漂移一天。
     */
    List<PendingVaccination> pendingVaccinations();

    record PendingVaccination(long itemId, long familyId, long childId,
                              String childName, String childBirthday,
                              String vaccineName, int doseNo, Integer doseTotal,
                              String plannedOn, int offsetDays, Integer doseAgeMonth) {
    }
}
