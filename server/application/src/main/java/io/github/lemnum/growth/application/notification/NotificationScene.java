package io.github.lemnum.growth.application.notification;

/**
 * 通知场景：业务语义，与渠道、模板、平台无关。
 *
 * <p>一个 scene 对应一个用户可开关的提醒类别。模板 ID / push payload type 都是场景在
 * 具体渠道上的"实现细节"，由适配器映射——领域层永远不出现 {@code tmplId}。
 */
public enum NotificationScene {

    /** 家人发布新日记（审核通过后）推给其他家庭成员。 */
    DIARY_PUBLISHED("diary_published"),

    /** 自己的日记收到赞 / 评论，每晚聚合一条。 */
    INTERACTION_DIGEST("interaction_digest"),

    /** 宝宝明天要打的疫苗，提前一天早上 8 点推给家庭成员。 */
    VACCINATION_REMINDER("vaccination_reminder");

    private final String key;

    NotificationScene(String key) {
        this.key = key;
    }

    public String key() {
        return key;
    }

    public static NotificationScene fromKey(String raw) {
        if (raw == null) {
            return null;
        }
        for (NotificationScene scene : values()) {
            if (scene.key.equals(raw)) {
                return scene;
            }
        }
        return null;
    }
}
