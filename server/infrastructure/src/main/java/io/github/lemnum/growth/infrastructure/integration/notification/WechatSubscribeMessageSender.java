package io.github.lemnum.growth.infrastructure.integration.notification;

import io.github.lemnum.growth.application.notification.ClientContext;
import io.github.lemnum.growth.application.notification.NotificationScene;
import io.github.lemnum.growth.application.port.NotificationSender;
import io.github.lemnum.growth.application.notification.NotificationSettingsService.TemplateProvider;
import io.github.lemnum.growth.infrastructure.integration.wechat.WechatAccessToken;
import io.github.lemnum.growth.infrastructure.integration.wechat.WechatApi;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * 微信订阅消息（服务通知）真实现：唯一出现微信字段的地方。
 *
 * <p><b>凭据只从本地注入</b>：AppID/Secret/模板 ID 走构造参数（由 Runtime 配置从环境变量读），
 * 绝不写进源码或仓库文件。模板 ID 也算半凭据，只通过 templates 接口在运行时下发给前端，
 * 不落到任何被提交的文件。
 *
 * <p><b>miniprogram_state 的坑</b>：它决定消息卡片跳哪个版本（developer/trial/formal），
 * 传错时微信返回 errcode=0 但真机收不到。这里按 ClientContext.env 严格映射，
 * 而不是读一个写死的配置——发布后客户端 env 自动变 prod，无需改代码。
 */
public class WechatSubscribeMessageSender implements NotificationSender, TemplateProvider {

    private static final Logger log = LoggerFactory.getLogger(WechatSubscribeMessageSender.class);
    private static final String SEND_URL = "https://api.weixin.qq.com/cgi-bin/message/subscribe/send";

    private final WechatAccessToken token;
    private final WechatApi api;
    private final ObjectMapper mapper = new ObjectMapper();
    private final Map<NotificationScene, String> templateIds;
    private final Duration timeout;

    public WechatSubscribeMessageSender(WechatAccessToken token, WechatApi api,
                                        Map<NotificationScene, String> templateIds, Duration timeout) {
        this.token = token;
        this.api = api;
        this.templateIds = templateIds;
        this.timeout = timeout;
    }

    @Override
    public String channel() {
        return CHANNEL_MINIAPP;
    }

    @Override
    public String templateId(NotificationScene scene) {
        return templateIds.get(scene);
    }

    @Override
    public Result send(NotificationRequest request) {
        String tmplId = templateIds.get(request.scene());
        if (tmplId == null || tmplId.isBlank()) {
            return Result.failed(Status.PERMANENT, "NO_TEMPLATE", "未配置场景模板 ID");
        }
        String state = stateOf(request.context().env());
        if (state == null) {
            return Result.failed(Status.PERMANENT, "NO_ENV", "无法确定小程序版本口径");
        }

        ObjectNode body = mapper.createObjectNode();
        body.put("touser", request.recipient());
        body.put("template_id", tmplId);
        body.put("miniprogram_state", state);
        body.put("lang", "zh_CN");
        // 点击卡片跳对应业务页。page 路径必须在 miniprogram_state 对应的版本里存在，否则 41030；
        // pages/diary/diary 与 pages/vaccine/vaccine 早在各版本就存在，所以安全。缺定位参数时不填，卡片落首页。
        String page = pageOf(request);
        if (page != null) {
            body.put("page", page);
        }
        ObjectNode data = body.putObject("data");
        // 字段键与线上已选模板的关键词一一对应（模板改了字段这里要跟着改）
        switch (request.scene()) {
            case DIARY_PUBLISHED -> {
                // 新日志提醒：日志作者 / 日志内容 / 发布时间 / 备注
                putThing(data, "thing1", request.payload().get("authorName"));
                putThing(data, "thing2", request.payload().get("content"));
                putValue(data, "time3", request.payload().get("occurredAt"));
                putThing(data, "thing5", request.payload().get("remark"));
            }
            case INTERACTION_DIGEST -> {
                // 通知类型 / 消息条数 / 消息来自 / 消息时间
                putThing(data, "thing1", request.payload().get("kind"));
                putThing(data, "thing2", request.payload().get("count"));
                putThing(data, "thing3", request.payload().get("detail"));
                putValue(data, "time6", request.payload().get("occurredAt"));
            }
            case VACCINATION_REMINDER -> {
                // 疫苗倒计时提醒（公共模板 54900）：疫苗 / 接种日期 / 还剩天数 / 温馨提示
                // 字段键与线上已选模板一一对应；换模板时只需改这一处
                String baby = request.payload().get("childName");
                String vaccine = request.payload().get("vaccineNames");
                putThing(data, "thing1", (baby == null ? "" : baby)
                        + (vaccine == null || vaccine.isBlank() ? "" : "：" + vaccine));
                putValue(data, "time2", request.payload().get("occurredAt"));
                putValue(data, "number3", "1");
                putThing(data, "thing6", request.payload().get("remark"));
            }
        }

        try {
            String url = SEND_URL + "?access_token=" + token.get();
            String raw = api.post(url, body.toString(), timeout);
            JsonNode response = mapper.readTree(raw);
            int errcode = response.path("errcode").asInt(0);
            if (errcode == 0) {
                return Result.ok();
            }
            String errmsg = response.path("errmsg").asString("");
            if (errcode == 40001 || errcode == 40014) {
                token.invalidate();
                return Result.failed(Status.TRANSIENT, String.valueOf(errcode), errmsg);
            }
            Status status = switch (errcode) {
                case 43101 -> Status.NO_QUOTA;
                case 47003, 40037, 41030, 45168 -> Status.PERMANENT;
                default -> Status.TRANSIENT;
            };
            log.warn("微信订阅消息发送失败 errcode={} errmsg={} scene={}",
                    errcode, errmsg, request.scene().key());
            return Result.failed(status, String.valueOf(errcode), errmsg);
        } catch (RuntimeException ex) {
            log.warn("微信订阅消息网络异常 scene={}", request.scene().key(), ex);
            return Result.failed(Status.TRANSIENT, "NETWORK", ex.getMessage());
        } catch (Exception ex) {
            log.warn("微信订阅消息解析异常 scene={}", request.scene().key(), ex);
            return Result.failed(Status.TRANSIENT, "PARSE", ex.getMessage());
        }
    }

    /**
     * 点击卡片后的跳转路径（不带前导 /，带查询参数）：
     * 日记类跳日记详情，接种提醒跳接种表并滚到对应剂次。
     * payload 缺定位参数或值不是正整数时返回 null——宁可不填（落首页）也不要把坏路径发给微信。
     */
    private static String pageOf(NotificationRequest request) {
        Map<String, String> payload = request.payload();
        if (payload == null) {
            return null;
        }
        String familyId = payload.get("familyId");
        if (request.scene() == NotificationScene.VACCINATION_REMINDER) {
            String childId = payload.get("childId");
            String focusId = payload.get("focusId");
            if (!isPositiveId(familyId) || !isPositiveId(childId) || !isPositiveId(focusId)) {
                return null;
            }
            return "pages/vaccine/vaccine?familyId=" + familyId
                    + "&childId=" + childId + "&focusId=" + focusId;
        }
        String diaryId = payload.get("diaryId");
        if (!isPositiveId(familyId) || !isPositiveId(diaryId)) {
            return null;
        }
        return "pages/diary/diary?familyId=" + familyId + "&diaryId=" + diaryId;
    }

    private static boolean isPositiveId(String raw) {
        if (raw == null || raw.isEmpty() || raw.length() > 19) {
            return false;
        }
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c < '0' || c > '9') {
                return false;
            }
        }
        return !raw.chars().allMatch(c -> c == '0');
    }

    /** thing 类型上限 20 字：再兜一层，防止用例层截断逻辑漏掉。 */
    private static void putThing(ObjectNode data, String key, String value) {
        String v = value == null ? "" : value;
        if (v.length() > 20) {
            v = v.substring(0, 20);
        }
        putValue(data, key, v);
    }

    private static void putValue(ObjectNode data, String key, String value) {
        ObjectNode node = data.putObject(key);
        node.put("value", value == null ? "" : value);
    }

    /** AppEnv → 微信 miniprogram_state。发布后 env 自动变 PROD，这里无需改。 */
    private static String stateOf(ClientContext.AppEnv env) {
        if (env == null) {
            return null;
        }
        return switch (env) {
            case DEV -> "developer";
            case TRIAL -> "trial";
            case PROD -> "formal";
        };
    }
}
