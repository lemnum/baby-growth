package io.github.lemnum.growth.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 日记的时刻精度（秒）与地点（V24）。
 *
 * <p>校验三件事：postTime 原样保留到秒、地点四列发布/编辑/清空语义完整、
 * 不合法地点（缺名称、缺坐标、越界）被 400/1000 拦住。
 */
class DiaryLocationE2ETest extends E2eSupport {

    @Test
    @DisplayName("发布带地点与秒级时间，详情原样读回；编辑可换地点/清空/改时刻")
    void publishAndEditLocationWithSecondPrecision() throws Exception {
        String token = login("mock:openid-location-owner", "13151000001");
        long familyId = createFamily(token, "有地点的家");
        long childId = addChild(familyId, token, "小满");

        // 整秒时间戳（去掉毫秒）：发布/编辑页选到秒后拼出来的就是这样
        long secondTime = (System.currentTimeMillis() - 3600_000L) / 1000 * 1000;
        String posted = callAuth(post("/api/families/" + familyId + "/diaries"), token,
                "{\"childId\":" + childId + ",\"title\":\"去公园\",\"content\":\"正文\","
                        + "\"postTime\":" + secondTime + ","
                        + "\"location\":{\"name\":\"人民公园\",\"address\":\"某某路 100 号\","
                        + "\"latitude\":31.2304,\"longitude\":121.4737}}");
        long diaryId = JsonPath.<Number>read(posted, "$.data.diaryId").longValue();
        awaitAuditLandedIfPassMode(diaryId);

        String detail = callAuth(get("/api/families/" + familyId + "/diaries/" + diaryId), token, null);
        assertThat(JsonPath.<Number>read(detail, "$.data.postTime").longValue()).isEqualTo(secondTime);
        assertThat(JsonPath.<String>read(detail, "$.data.location.name")).isEqualTo("人民公园");
        assertThat(JsonPath.<String>read(detail, "$.data.location.address")).isEqualTo("某某路 100 号");
        assertThat(JsonPath.<Number>read(detail, "$.data.location.latitude").doubleValue())
                .isEqualTo(31.2304);
        assertThat(JsonPath.<Number>read(detail, "$.data.location.longitude").doubleValue())
                .isEqualTo(121.4737);

        // 编辑：改成另一个整秒时刻 + 另一处地点
        long movedTime = secondTime + 125_000L;
        String updated = callAuth(put("/api/families/" + familyId + "/diaries/" + diaryId), token,
                "{\"title\":\"去公园\",\"content\":\"正文\",\"postTime\":" + movedTime + ","
                        + "\"location\":{\"name\":\"动物园\",\"address\":\"\","
                        + "\"latitude\":39.9042,\"longitude\":116.4074}}");
        assertThat(JsonPath.<Number>read(updated, "$.data.postTime").longValue()).isEqualTo(movedTime);
        assertThat(JsonPath.<String>read(updated, "$.data.location.name")).isEqualTo("动物园");
        assertThat(JsonPath.<Object>read(updated, "$.data.location.address")).isNull();
        awaitAuditLandedIfPassMode(diaryId);

        // 编辑：不传 location（等价 null）→ 清掉地点，时刻不变
        String cleared = callAuth(put("/api/families/" + familyId + "/diaries/" + diaryId), token,
                "{\"title\":\"去公园\",\"content\":\"正文\",\"location\":null}");
        assertThat(JsonPath.<Object>read(cleared, "$.data.location")).isNull();
        assertThat(JsonPath.<Number>read(cleared, "$.data.postTime").longValue()).isEqualTo(movedTime);
        awaitAuditLandedIfPassMode(diaryId);

        // 不合法地点：只有坐标没有名称 / 只有纬度缺经度 / 纬度越界 → 400/1000
        String[] badLocations = {
                "\"location\":{\"latitude\":31.2,\"longitude\":121.4}",
                "\"location\":{\"name\":\"某地\",\"latitude\":31.2}",
                "\"location\":{\"name\":\"某地\",\"latitude\":91,\"longitude\":121.4}",
        };
        for (String bad : badLocations) {
            String rejected = callExpect(post("/api/families/" + familyId + "/diaries"), 400, token,
                    "{\"childId\":" + childId + ",\"title\":\"坏地点\",\"content\":\"正文\"," + bad + "}");
            assertThat(JsonPath.<Integer>read(rejected, "$.code")).isEqualTo(1000);
        }
    }
}
