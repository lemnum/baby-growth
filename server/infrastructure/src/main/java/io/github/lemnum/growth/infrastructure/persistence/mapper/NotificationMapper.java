package io.github.lemnum.growth.infrastructure.persistence.mapper;

import io.github.lemnum.growth.infrastructure.persistence.entity.NotificationChannelBinding;
import io.github.lemnum.growth.infrastructure.persistence.entity.NotificationDelivery;
import io.github.lemnum.growth.infrastructure.persistence.entity.NotificationPreference;
import io.github.lemnum.growth.infrastructure.persistence.entity.NotificationQuota;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import java.util.List;
import java.util.Map;
import org.apache.ibatis.annotations.Param;

/**
 * 通知域 Mapper：四张表共用一个接口，把 CAS / upsert / 聚合查询都放 XML。
 *
 * <p>为什么不放四个 Mapper：这些写经常要一起改（授权 = 配额 + 绑定；发送 = 坑位 + 日志 + 配额），
 * 拆成四个只是多四处 Bean 声明，没有收益。
 */
public interface NotificationMapper
        extends BaseMapper<NotificationPreference> {

    // ----- preference -----
    int upsertPreference(@Param("userId") long userId, @Param("sceneKey") String sceneKey,
                         @Param("channel") String channel, @Param("enabled") int enabled,
                         @Param("now") long now);

    List<Map<String, Object>> listPreferences(@Param("userId") long userId,
                                              @Param("channel") String channel);

    Integer preferenceEnabled(@Param("userId") long userId, @Param("sceneKey") String sceneKey,
                              @Param("channel") String channel);

    // ----- quota -----
    int ensureQuota(@Param("userId") long userId, @Param("sceneKey") String sceneKey,
                    @Param("channel") String channel, @Param("now") long now);

    int grantQuota(@Param("userId") long userId, @Param("sceneKey") String sceneKey,
                   @Param("channel") String channel, @Param("max") int max, @Param("now") long now);

    Integer remainingOf(@Param("userId") long userId, @Param("sceneKey") String sceneKey,
                        @Param("channel") String channel);

    /** CAS 扣减：remaining>0 才扣，同时 consumed_total+1。返回受影响行数。 */
    int consumeQuota(@Param("userId") long userId, @Param("sceneKey") String sceneKey,
                     @Param("channel") String channel, @Param("now") long now);

    /** 回补：封顶 max，防异常放大刷爆次数。 */
    int refundQuota(@Param("userId") long userId, @Param("sceneKey") String sceneKey,
                    @Param("channel") String channel, @Param("max") int max, @Param("now") long now);

    Map<String, Object> quotaRow(@Param("userId") long userId, @Param("sceneKey") String sceneKey,
                                 @Param("channel") String channel);

    // ----- binding -----
    int upsertBinding(@Param("userId") long userId, @Param("channel") String channel,
                      @Param("externalRef") String externalRef, @Param("platform") String platform,
                      @Param("env") String env, @Param("version") String version,
                      @Param("now") long now);

    int markGranted(@Param("userId") long userId, @Param("channel") String channel,
                    @Param("env") String env, @Param("platform") String platform,
                    @Param("now") long now);

    Map<String, Object> bindingRow(@Param("userId") long userId, @Param("channel") String channel);

    /** 从登录身份表取小程序 openid；identifier 的 appid 前缀由 SQL 去掉。 */
    String openidOf(@Param("userId") long userId);

    /** 授权上报时若绑定行还不存在，用它先建一条（external_ref 可能稍后才由 openid 解析出来）。 */
    int ensureBinding(@Param("userId") long userId, @Param("channel") String channel,
                      @Param("now") long now);

    // ----- delivery（坑位 + 日志同一张表） -----
    /** 占坑：INSERT OR IGNORE，返回 1 表示抢到。 */
    int reserveDelivery(@Param("userId") long userId, @Param("sceneKey") String sceneKey,
                        @Param("channel") String channel, @Param("dedupeKey") String dedupeKey,
                        @Param("platform") String platform, @Param("env") String env,
                        @Param("version") String version, @Param("now") long now);

    /** 坐实坑位：补写发送结果（坑位行已存在，只更新 result_code/raw_code）。 */
    int settleDelivery(@Param("dedupeKey") String dedupeKey, @Param("resultCode") String resultCode,
                       @Param("rawCode") String rawCode);

    /** 回补时删坑位，让下一轮能重试。 */
    int releaseDelivery(@Param("dedupeKey") String dedupeKey);

    // ----- watermark -----
    String watermark(@Param("key") String key);

    int upsertWatermark(@Param("key") String key, @Param("value") String value,
                        @Param("now") long now);

    // ----- 链路查询 -----
    List<Long> activeFamilyMemberIds(@Param("familyId") long familyId,
                                     @Param("excludeUserId") long excludeUserId);

    List<Map<String, Object>> interactionCountsSince(@Param("since") long since,
                                                     @Param("now") long now);

    Map<String, Object> diaryForNotification(@Param("diaryId") long diaryId);

    List<Map<String, Object>> pendingVaccinations();
}
