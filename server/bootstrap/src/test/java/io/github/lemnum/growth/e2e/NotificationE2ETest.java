package io.github.lemnum.growth.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import com.jayway.jsonpath.JsonPath;
import io.github.lemnum.growth.application.port.NotificationStore;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * 通知链路端到端：验证偏好开关、授权记配额、拒绝不记次数、授权上下文落库，
 * 以及发布通知快照里的作者称呼取「家庭称谓 → 昵称」。
 *
 * <p>默认 mock sender（不需凭据），所以能真实验证"授权→配额"的台账逻辑。
 */
class NotificationE2ETest extends E2eSupport {

    private static final String CHANNEL = "miniapp_subscribe";
    private static final String URL = "/api/me/notification/preferences?channel=" + CHANNEL;

    @Autowired
    private NotificationStore notificationStore;

    @SuppressWarnings("unchecked")
    private Map<String, Object> item(String body, String sceneKey) {
        List<Map<String, Object>> items = JsonPath.read(body, "$.data.items");
        return items.stream()
                .filter(it -> sceneKey.equals(it.get("sceneKey")))
                .findFirst().orElseThrow();
    }

    @Test
    void preferencesGrantAndHeaderRouting() throws Exception {
        String token = login("notify-openid-1", "13161000001");

        // 1) 初始偏好：两个场景都有，配额为 0（表无行时按场景补齐默认值）
        String body = callAuth(get(URL), token, null);
        List<Map<String, Object>> items = JsonPath.read(body, "$.data.items");
        assertThat(items).hasSize(2);
        assertThat(item(body, "diary_published").get("remaining")).isEqualTo(0);
        assertThat(item(body, "interaction_digest").get("enabled")).isEqualTo(false);

        // 2) 开开关：enabled 变 true，配额不变（开关与配额分家）
        String switched = callAuth(put(URL)
                .contentType("application/json")
                .content("{\"items\":[{\"sceneKey\":\"diary_published\",\"enabled\":true}]}"),
                token, null);
        assertThat(item(switched, "diary_published").get("enabled")).isEqualTo(true);
        assertThat(item(switched, "diary_published").get("remaining")).isEqualTo(0);

        // 3) 授权 accept：配额 +1
        String granted = callAuth(post("/api/me/notification/grants?channel=" + CHANNEL)
                .contentType("application/json")
                .content("{\"context\":{\"platform\":\"miniapp\",\"env\":\"trial\",\"version\":\"1.0.0\"},"
                        + "\"grants\":[{\"sceneKey\":\"diary_published\",\"result\":\"accept\"}]}"),
                token, null);
        assertThat(item(granted, "diary_published").get("remaining")).isEqualTo(1);
        assertThat(item(granted, "diary_published").get("grantedTotal")).isEqualTo(1);

        // 4) reject 不记次数
        String rejected = callAuth(post("/api/me/notification/grants?channel=" + CHANNEL)
                .contentType("application/json")
                .content("{\"context\":{\"platform\":\"miniapp\",\"env\":\"prod\"},"
                        + "\"grants\":[{\"sceneKey\":\"diary_published\",\"result\":\"reject\"}]}"),
                token, null);
        assertThat(item(rejected, "diary_published").get("remaining")).isEqualTo(1);

        // 5) 授权那一刻的上下文固化为不可变快照（不被后续请求的 prod 覆盖）
        String grantedEnv = jdbc.queryForObject(
                "SELECT granted_env FROM notification_channel_binding WHERE channel = ?",
                String.class, CHANNEL);
        assertThat(grantedEnv).isEqualTo("trial");

        // 6) 授权时从登录身份解析出 openid 落到 binding——否则异步发送找不到接收人
        String externalRef = jdbc.queryForObject(
                "SELECT external_ref FROM notification_channel_binding WHERE channel = ?",
                String.class, CHANNEL);
        assertThat(externalRef).isEqualTo("notify-openid-1");
    }

    @Test
    @DisplayName("新日记通知：作者称呼优先取家庭称谓，其次昵称，都没有才是空串（发送侧兜底家人）")
    void publishedDiaryAuthorPrefersRelationOverNickname() throws Exception {
        // 1) 创建者设了称谓"妈妈"（建号时 nickname 是空串）：通知里必须是"妈妈"，不能是"家人"
        String owner = login("notify-author-1", "13161000011");
        long familyId = createFamily(owner, "通知称谓家");
        long childId = addChild(familyId, owner, "豆豆");
        long ownerMemberId = jdbc.queryForObject(
                "SELECT owner_member_id FROM family WHERE id = ?", Long.class, familyId);
        callAuth(put("/api/families/" + familyId + "/children/" + childId
                + "/relations/" + ownerMemberId), owner, "{\"relation\":\"妈妈\"}");
        long diary1 = postDiaryId(familyId, owner, childId, "第一张", "notify-author-1");
        assertThat(notificationStore.diaryForNotification(diary1).authorName()).isEqualTo("妈妈");

        // 2) 另一位家长没设称谓、昵称也是空串：快照给空串（发送侧兜底"家人"）
        String dad = login("notify-author-2", "13161000012");
        long dadUserId = userIdOf(dad);
        joinAsParent(familyId, dadUserId);
        long diary2 = postDiaryId(familyId, dad, childId, "第二张", "notify-author-2");
        assertThat(notificationStore.diaryForNotification(diary2).authorName()).isEmpty();

        // 3) 只设了昵称：回落到昵称
        jdbc.update("UPDATE sys_user SET nickname = '阿宝爸爸' WHERE id = ?", dadUserId);
        long diary3 = postDiaryId(familyId, dad, childId, "第三张", "notify-author-3");
        assertThat(notificationStore.diaryForNotification(diary3).authorName()).isEqualTo("阿宝爸爸");

        // 4) 再设称谓：称谓优先于昵称（与详情页 authorRelation → authorName 同顺序）
        long dadMemberId = jdbc.queryForObject(
                "SELECT id FROM family_member WHERE family_id = ? AND user_id = ? AND deleted_seq = 0",
                Long.class, familyId, dadUserId);
        callAuth(put("/api/families/" + familyId + "/children/" + childId
                + "/relations/" + dadMemberId), owner, "{\"relation\":\"爸爸\"}");
        long diary4 = postDiaryId(familyId, dad, childId, "第四张", "notify-author-4");
        assertThat(notificationStore.diaryForNotification(diary4).authorName()).isEqualTo("爸爸");
    }
}
