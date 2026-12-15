package io.github.lemnum.growth.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import com.jayway.jsonpath.JsonPath;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 生长记录：身高/体重/头围，一天一条，加百分位参考曲线。
 *
 * <p>按"每个决定都有一个会静默出错的实现方式"组织：
 * <ol>
 *   <li><b>没量的一项必须是 {@code null} 而不是 0</b>：0 厘米在曲线上是一个贴地点，
 *       读起来像"这个月一点没长"，而那是个完全不同的结论</li>
 *   <li><b>一天一条由唯一索引兜底</b>，不是"先查后插"：两个端同时提交时两边都查到"没有"，
 *       于是列表里出现两条同一天的记录，且没有任何接口能修</li>
 *   <li><b>可带小数的换算</b>：库里是整数放大（毫米/克），接口是 cm/kg。
 *       少除或多除一次 10/1000 都会得到"66.0 cm"这种看着像量错了的数</li>
 *   <li><b>月龄不落库</b>：它由生日算出来，改生日就该变</li>
 *   <li><b>参考曲线只在"有表"时给</b>：性别未知、或指标是头围时 {@code reference} 必须是
 *       {@code null}——拿男孩的表套给不知道性别的孩子，等于用一条偏高的线告诉家长"孩子偏矮"</li>
 *   <li><b>写要有 {@code growth.edit}</b>，读谁都能读（含冷静期）</li>
 * </ol>
 *
 * <p>手机号独占 {@code 13150000xxx} 段（见 E2eSupport 的分配表）。
 */
class GrowthRecordE2ETest extends E2eSupport {

    private static final String PHONE_BASE = "13150000";

    /** 与 E2eSupport.addChild 造的档案对齐：生日 2025-06-01、性别 female。 */
    private static final String BIRTHDAY = "2025-06-01";

    private String growthPath(long familyId, long childId) {
        return "/api/families/" + familyId + "/children/" + childId + "/growth";
    }

    // ------------------------------------------------------------------ 新增与列表

    @Test
    @DisplayName("新增：三项换回 cm/kg、月龄由生日算、列表按日期倒序")
    void createAndList() throws Exception {
        String token = login("gr-owner-1", PHONE_BASE + "001");
        long familyId = createFamily(token, "生长家");
        long childId = addChild(familyId, token, "朵朵");

        // 2026-06-01 距生日整一年 → 365 / 30.4375 ≈ 12.0 个月
        String created = callAuth(post(growthPath(familyId, childId)), token,
                "{\"measuredOn\":\"2026-06-01\",\"heightCm\":76.7,\"weightKg\":10.15,\"headCm\":46.2}");
        long firstId = JsonPath.<Number>read(created, "$.data.id").longValue();
        assertThat(JsonPath.<String>read(created, "$.data.measuredOn")).isEqualTo("2026-06-01");
        assertThat(JsonPath.<Double>read(created, "$.data.heightCm")).isEqualTo(76.7);
        assertThat(JsonPath.<Double>read(created, "$.data.weightKg")).isEqualTo(10.15);
        assertThat(JsonPath.<Double>read(created, "$.data.headCm")).isEqualTo(46.2);
        assertThat(JsonPath.<Double>read(created, "$.data.ageMonths")).isCloseTo(12.0, within(0.05));
        assertThat(JsonPath.<String>read(created, "$.data.recordedByName")).isNotBlank();

        // 没量的一项传 null：返回 null，不是 0
        callAuth(post(growthPath(familyId, childId)), token,
                "{\"measuredOn\":\"2026-03-01\",\"heightCm\":71.2,\"weightKg\":null,\"headCm\":null}");

        String list = callAuth(get(growthPath(familyId, childId)), token, null);
        assertThat(JsonPath.<Number>read(list, "$.data.total").intValue()).isEqualTo(2);
        assertThat(JsonPath.<Number>read(list, "$.data.page").intValue()).isEqualTo(1);
        List<Map<String, Object>> items = JsonPath.read(list, "$.data.items");
        assertThat(items).hasSize(2);
        assertThat(items.get(0).get("measuredOn")).as("最近的排最前").isEqualTo("2026-06-01");
        assertThat(items.get(1).get("measuredOn")).isEqualTo("2026-03-01");
        assertThat(items.get(1).get("weightKg")).isNull();
        assertThat(items.get(1).get("headCm")).isNull();
        assertThat((Double) items.get(1).get("heightCm")).isEqualTo(71.2);

        // 记录人名字走"昵称优先、空昵称回落到账号名"
        long userId = userIdOf(token);
        jdbc.update("UPDATE sys_user SET nickname = ? WHERE id = ?", "朵朵妈", userId);
        String after = callAuth(get(growthPath(familyId, childId)), token, null);
        assertThat(JsonPath.<String>read(after, "$.data.items[0].recordedByName")).isEqualTo("朵朵妈");

        // 记录人的"家庭身份"优先于昵称：称谓设了就该显示"爸爸 / 妈妈"，
        // 而不是账号名（user_1325… 那种）。列表这一行是"谁量的"，家人互相认的是称谓。
        assertThat(JsonPath.<Object>read(after, "$.data.items[0].recordedByRelation")).isNull();
        long memberId = jdbc.queryForObject(
                "SELECT id FROM family_member WHERE family_id = ? AND user_id = ? AND status = 'active'",
                Long.class, familyId, userId);
        callAuth(put("/api/families/" + familyId + "/children/" + childId + "/relations/" + memberId),
                token, "{\"relation\":\"爸爸\"}");
        String withRelation = callAuth(get(growthPath(familyId, childId)), token, null);
        assertThat(JsonPath.<String>read(withRelation, "$.data.items[0].recordedByRelation"))
                .isEqualTo("爸爸");

        // 删掉再查，列表立刻少一条
        callAuth(delete(growthPath(familyId, childId) + "/" + firstId), token, null);
        String shrunk = callAuth(get(growthPath(familyId, childId)), token, null);
        assertThat(JsonPath.<Number>read(shrunk, "$.data.total").intValue()).isEqualTo(1);
    }

    @Test
    @DisplayName("分页：pageSize 生效、total 是总数、越界页返回空列表")
    void paging() throws Exception {
        String token = login("gr-owner-2", PHONE_BASE + "002");
        long familyId = createFamily(token, "分页家");
        long childId = addChild(familyId, token, "果果");

        String[] heights = {"60.1", "60.2", "60.3"};
        for (int i = 1; i <= 3; i++) {
            callAuth(post(growthPath(familyId, childId)), token,
                    "{\"measuredOn\":\"2026-0" + i + "-05\",\"heightCm\":" + heights[i - 1] + "}");
        }
        String firstPage = getWithQuery(growthPath(familyId, childId) + "?page=1&pageSize=2", token);
        assertThat(JsonPath.<Number>read(firstPage, "$.data.total").intValue()).isEqualTo(3);
        assertThat(JsonPath.<Number>read(firstPage, "$.data.pageSize").intValue()).isEqualTo(2);
        assertThat(JsonPath.<List<Object>>read(firstPage, "$.data.items")).hasSize(2);

        String secondPage = getWithQuery(growthPath(familyId, childId) + "?page=2&pageSize=2", token);
        assertThat(JsonPath.<List<Object>>read(secondPage, "$.data.items")).hasSize(1);

        String beyond = getWithQuery(growthPath(familyId, childId) + "?page=9&pageSize=2", token);
        assertThat(JsonPath.<List<Object>>read(beyond, "$.data.items")).isEmpty();
        assertThat(JsonPath.<Number>read(beyond, "$.data.total").intValue()).as("总数不随页变")
                .isEqualTo(3);
    }

    /** 带查询参数的 GET。失败时把响应体带进断言消息里，否则只能看到一个光秃秃的 400。 */
    private String getWithQuery(String url, String token) throws Exception {
        var response = mvc.perform(get(url).header("Authorization", "Bearer " + token))
                .andReturn().getResponse();
        String body = response.getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        assertThat(response.getStatus()).as("响应体：%s", body).isEqualTo(200);
        return body;
    }

    // ------------------------------------------------------------------ 一天一条

    @Test
    @DisplayName("一天一条：同日再提交 409/5017，删掉那天后可重录，编辑自己不被自己挡住")
    void oneRecordPerDay() throws Exception {
        String token = login("gr-owner-3", PHONE_BASE + "003");
        long familyId = createFamily(token, "一天一条家");
        long childId = addChild(familyId, token, "朵朵");
        String path = growthPath(familyId, childId);

        String created = callAuth(post(path), token, "{\"measuredOn\":\"2026-05-10\",\"heightCm\":70.1}");
        long recordId = JsonPath.<Number>read(created, "$.data.id").longValue();

        String dup = callExpect(post(path), 409, token, "{\"measuredOn\":\"2026-05-10\",\"heightCm\":70.5}");
        assertThat(JsonPath.<Number>read(dup, "$.code").intValue()).as("同日重复是 5017").isEqualTo(5017);

        // 编辑同一条、日期不变：不能被自己挡住（existsOnDate 必须排除自己）
        String own = callAuth(put(path + "/" + recordId), token,
                "{\"measuredOn\":\"2026-05-10\",\"heightCm\":70.6}");
        assertThat(JsonPath.<Double>read(own, "$.data.heightCm")).isEqualTo(70.6);

        // 改成另一条已占用的日期 → 5017
        callAuth(post(path), token, "{\"measuredOn\":\"2026-05-11\",\"heightCm\":70.9}");
        String moved = callExpect(put(path + "/" + recordId), 409, token,
                "{\"measuredOn\":\"2026-05-11\",\"heightCm\":70.6}");
        assertThat(JsonPath.<Number>read(moved, "$.code").intValue()).isEqualTo(5017);

        // 软删之后同一天能重新录：唯一索引带 WHERE deleted_seq = 0，死行不该占位
        callAuth(delete(path + "/" + recordId), token, null);
        String again = callAuth(post(path), token, "{\"measuredOn\":\"2026-05-10\",\"heightCm\":70.2}");
        assertThat(JsonPath.<Number>read(again, "$.data.id").longValue()).isNotEqualTo(recordId);
        assertThat(JsonPath.<Double>read(again, "$.data.heightCm")).isEqualTo(70.2);
    }

    @Test
    @DisplayName("整包替换：漏传的字段等于清空（不是保留）")
    void fullReplaceOnUpdate() throws Exception {
        String token = login("gr-owner-4", PHONE_BASE + "004");
        long familyId = createFamily(token, "整包家");
        long childId = addChild(familyId, token, "朵朵");
        String path = growthPath(familyId, childId);

        long recordId = JsonPath.<Number>read(callAuth(post(path), token,
                "{\"measuredOn\":\"2026-04-01\",\"heightCm\":68.0,\"weightKg\":8.2,\"headCm\":44.0}"),
                "$.data.id").longValue();

        // 只带身高：另外两项按整包语义被清空。前端若想保留必须把原值带回来
        String updated = callAuth(put(path + "/" + recordId), token,
                "{\"measuredOn\":\"2026-04-01\",\"heightCm\":68.4}");
        assertThat(JsonPath.<Double>read(updated, "$.data.heightCm")).isEqualTo(68.4);
        assertThat(JsonPath.<Object>read(updated, "$.data.weightKg")).isNull();
        assertThat(JsonPath.<Object>read(updated, "$.data.headCm")).isNull();
    }

    // ------------------------------------------------------------------ 校验

    @Test
    @DisplayName("校验：三项全空 1045、越界 1046、日期三种违反都是 1047")
    void validation() throws Exception {
        String token = login("gr-owner-5", PHONE_BASE + "005");
        long familyId = createFamily(token, "校验家");
        long childId = addChild(familyId, token, "朵朵");
        String path = growthPath(familyId, childId);

        assertThat(codeOf(callExpect(post(path), 400, token, "{\"measuredOn\":\"2026-05-01\"}")))
                .as("三项全空").isEqualTo(1045);

        assertThat(codeOf(callExpect(post(path), 400, token,
                "{\"measuredOn\":\"2026-05-01\",\"heightCm\":0.5}"))).as("身高 0.5 cm 越界").isEqualTo(1046);
        assertThat(codeOf(callExpect(post(path), 400, token,
                "{\"measuredOn\":\"2026-05-01\",\"heightCm\":251}"))).isEqualTo(1046);
        assertThat(codeOf(callExpect(post(path), 400, token,
                "{\"measuredOn\":\"2026-05-01\",\"weightKg\":0.4}"))).as("体重下限 0.5 kg").isEqualTo(1046);
        assertThat(codeOf(callExpect(post(path), 400, token,
                "{\"measuredOn\":\"2026-05-01\",\"headCm\":71}"))).isEqualTo(1046);

        // 边界值应当放过：范围是闭区间
        callAuth(post(path), token, "{\"measuredOn\":\"2026-05-01\",\"heightCm\":30,\"weightKg\":0.5}");
        callAuth(delete(path + "/" + JsonPath.<Number>read(
                callAuth(get(path), token, null), "$.data.items[0].id").longValue()), token, null);
        callAuth(post(path), token, "{\"measuredOn\":\"2026-05-02\",\"heightCm\":250,\"headCm\":70}");

        assertThat(codeOf(callExpect(post(path), 400, token,
                "{\"measuredOn\":\"2026/05/03\",\"heightCm\":70}"))).as("日期格式").isEqualTo(1047);
        assertThat(codeOf(callExpect(post(path), 400, token,
                "{\"measuredOn\":\"2099-01-01\",\"heightCm\":70}"))).as("未来日期").isEqualTo(1047);
        assertThat(codeOf(callExpect(post(path), 400, token,
                "{\"measuredOn\":\"2025-05-31\",\"heightCm\":70}"))).as("早于生日").isEqualTo(1047);
        // 生日当天可以：36.2 天不是问题，"不早于"是闭区间
        callAuth(post(path), token, "{\"measuredOn\":\"" + BIRTHDAY + "\",\"heightCm\":50.3}");
    }

    @Test
    @DisplayName("精度：两位小数的体重不被压成一位，一位小数的身高不被四舍五入到整数")
    void precision() throws Exception {
        String token = login("gr-owner-6", PHONE_BASE + "006");
        long familyId = createFamily(token, "精度家");
        long childId = addChild(familyId, token, "朵朵");

        String created = callAuth(post(growthPath(familyId, childId)), token,
                "{\"measuredOn\":\"2026-02-01\",\"heightCm\":66.5,\"weightKg\":7.42,\"headCm\":42.05}");
        assertThat(JsonPath.<Double>read(created, "$.data.heightCm")).isEqualTo(66.5);
        assertThat(JsonPath.<Double>read(created, "$.data.weightKg")).isEqualTo(7.42);
        // 头围只保留一位：42.05 → 42.1（库里是 420.5 → 421 毫米）
        assertThat(JsonPath.<Double>read(created, "$.data.headCm")).isEqualTo(42.1);
    }

    // ------------------------------------------------------------------ 权限

    @Test
    @DisplayName("权限：亲友 3007、非成员 4004、跨家庭宝宝 4005、创建者关掉开关后家长 3007")
    void permissions() throws Exception {
        String owner = login("gr-owner-7", PHONE_BASE + "007");
        long familyId = createFamily(owner, "权限家");
        long childId = addChild(familyId, owner, "朵朵");
        String path = growthPath(familyId, childId);

        String relative = login("gr-relative-7", PHONE_BASE + "008");
        joinAsRelative(familyId, userIdOf(relative));
        assertThat(codeOf(callExpect(post(path), 403, relative,
                "{\"measuredOn\":\"2026-05-01\",\"heightCm\":70}"))).as("亲友默认没有 growth.edit")
                .isEqualTo(3007);
        // 但读得到：亲友是"只读"，不是"什么都看不到"
        assertThat(callAuth(get(path), relative, null)).contains("\"total\"");

        String parent = login("gr-parent-7", PHONE_BASE + "009");
        joinAsParent(familyId, userIdOf(parent));
        callAuth(post(path), parent, "{\"measuredOn\":\"2026-05-01\",\"heightCm\":70}");

        // 创建者关掉"家长·编辑生长记录"：家长立刻写不了
        jdbc.update("UPDATE family_role_permission SET allow = 0 "
                + "WHERE family_id = ? AND role_code = 'parent' AND perm_code = 'growth.edit'", familyId);
        assertThat(codeOf(callExpect(post(path), 403, parent,
                "{\"measuredOn\":\"2026-05-02\",\"heightCm\":70}"))).isEqualTo(3007);
        // 创建者短路：他自己关掉也照样能写（配置页写着"创建者始终拥有全部权限"）
        callAuth(post(path), owner, "{\"measuredOn\":\"2026-05-02\",\"heightCm\":70}");

        String stranger = login("gr-stranger-7", PHONE_BASE + "010");
        assertThat(codeOf(callExpect(post(path), 404, stranger,
                "{\"measuredOn\":\"2026-05-03\",\"heightCm\":70}"))).as("非成员：404 不泄露家庭存在")
                .isEqualTo(4004);

        // 别人家的 childId 挂到我家路径上。这里不新建第二个家庭：普通用户默认只能有一个
        // （配额 1），要造"另一个家庭的孩子"只能换个人建家庭，再把宝宝行直接写进去
        String other = login("gr-other-7", PHONE_BASE + "016");
        long otherFamily = createFamily(other, "别人家");
        jdbc.update("INSERT INTO child(family_id, name, gender, birthday, birth_order, "
                        + "created_by, created_at, deleted_seq) VALUES (?, ?, 'female', ?, 1, ?, ?, 0)",
                otherFamily, "别人家的孩子", BIRTHDAY, userIdOf(other), System.currentTimeMillis());
        long otherChild = jdbc.queryForObject("SELECT id FROM child WHERE family_id = ? "
                + "ORDER BY id DESC LIMIT 1", Long.class, otherFamily);
        assertThat(codeOf(callExpect(post(growthPath(familyId, otherChild)), 404, owner,
                "{\"measuredOn\":\"2026-05-03\",\"heightCm\":70}"))).as("宝宝不属于这个家庭")
                .isEqualTo(4005);
    }

    @Test
    @DisplayName("状态：家庭冷静期 3012、宝宝在删除倒计时 3020，两者都仍然读得到")
    void frozenFamilyAndPendingChild() throws Exception {
        String owner = login("gr-owner-8", PHONE_BASE + "011");
        long familyId = createFamily(owner, "冷静期家");
        long childId = addChild(familyId, owner, "朵朵");
        String path = growthPath(familyId, childId);
        callAuth(post(path), owner, "{\"measuredOn\":\"2026-05-01\",\"heightCm\":70}");

        callAuth(post("/api/families/" + familyId + "/delete-request"), owner,
                "{\"confirmName\":\"冷静期家\"}");
        assertThat(codeOf(callExpect(post(path), 403, owner,
                "{\"measuredOn\":\"2026-05-02\",\"heightCm\":70}"))).as("冷静期不能写").isEqualTo(3012);
        assertThat(callAuth(get(path), owner, null)).as("冷静期仍能读").contains("\"total\":1");

        // 撤销删除，再把宝宝置成待删除。
        // 两个字段都要写：pending_delete_at 是"在倒计时"的判据，purge_at 只是到期时刻——
        // 只写 purge_at 的话档案看起来一切正常（findPendingPurgeAt 要求 pending_delete_at 非空）
        callAuth(post("/api/families/" + familyId + "/delete-cancel"), owner, null);
        long now = System.currentTimeMillis();
        jdbc.update("UPDATE child SET pending_delete_at = ?, purge_at = ? WHERE id = ?",
                now, now + 7 * 24 * 3600_000L, childId);
        assertThat(codeOf(callExpect(post(path), 403, owner,
                "{\"measuredOn\":\"2026-05-03\",\"heightCm\":70}"))).as("宝宝待删除只读").isEqualTo(3020);
        assertThat(callAuth(get(path), owner, null)).contains("\"total\":1");
    }

    @Test
    @DisplayName("删除：重复删 404/4006，改不存在的记录 404/4006")
    void deleteTwice() throws Exception {
        String token = login("gr-owner-9", PHONE_BASE + "012");
        long familyId = createFamily(token, "删除家");
        long childId = addChild(familyId, token, "朵朵");
        String path = growthPath(familyId, childId);

        long recordId = JsonPath.<Number>read(callAuth(post(path), token,
                "{\"measuredOn\":\"2026-05-01\",\"heightCm\":70}"), "$.data.id").longValue();
        callAuth(delete(path + "/" + recordId), token, null);
        assertThat(codeOf(callExpect(delete(path + "/" + recordId), 404, token, null)))
                .isEqualTo(4006);
        assertThat(codeOf(callExpect(put(path + "/" + recordId), 404, token,
                "{\"measuredOn\":\"2026-05-01\",\"heightCm\":70}"))).isEqualTo(4006);
        assertThat(codeOf(callExpect(delete(path + "/999999"), 404, token, null))).isEqualTo(4006);
    }

    // ------------------------------------------------------------------ 曲线

    @Test
    @DisplayName("曲线：身高有参考线（女童表首行 P50=50.3）、点只含有值的、按年龄升序")
    void seriesHeight() throws Exception {
        String token = login("gr-owner-10", PHONE_BASE + "013");
        long familyId = createFamily(token, "曲线家");
        long childId = addChild(familyId, token, "朵朵");
        String path = growthPath(familyId, childId);

        callAuth(post(path), token, "{\"measuredOn\":\"2026-01-10\",\"heightCm\":73.0}");
        callAuth(post(path), token, "{\"measuredOn\":\"2025-12-10\",\"heightCm\":71.0}");
        // 只有体重的一条：不该出现在身高曲线里
        callAuth(post(path), token, "{\"measuredOn\":\"2026-02-10\",\"weightKg\":8.8}");

        String series = callAuth(get(path + "/series?metric=height"), token, null);
        assertThat(JsonPath.<String>read(series, "$.data.metric")).isEqualTo("height");
        assertThat(JsonPath.<String>read(series, "$.data.unit")).as("单位由服务端给").isEqualTo("cm");
        assertThat(JsonPath.<String>read(series, "$.data.reference.source")).contains("WS/T 423");

        // 女童身高表：0 月 P3/P50/P97 = 46.8 / 50.3 / 53.8，横轴 0–81 共 44 个点
        assertThat(JsonPath.<Number>read(series, "$.data.reference.ageMonths[0]").intValue()).isZero();
        assertThat(JsonPath.<Double>read(series, "$.data.reference.p50[0]")).isEqualTo(50.3);
        assertThat(JsonPath.<Double>read(series, "$.data.reference.p3[0]")).isEqualTo(46.8);
        assertThat(JsonPath.<Double>read(series, "$.data.reference.p97[0]")).isEqualTo(53.8);
        assertThat(JsonPath.<List<Object>>read(series, "$.data.reference.ageMonths")).hasSize(44);
        assertThat(JsonPath.<Number>read(series, "$.data.reference.ageMonths[43]").intValue())
                .as("最后一行是 6 岁 9 月").isEqualTo(81);

        List<Map<String, Object>> points = JsonPath.read(series, "$.data.points");
        assertThat(points).as("只有体重的那条不进身高曲线").hasSize(2);
        assertThat(points.get(0).get("measuredOn")).as("按年龄升序").isEqualTo("2025-12-10");
        assertThat(points.get(1).get("measuredOn")).isEqualTo("2026-01-10");
        assertThat((Double) points.get(0).get("value")).isEqualTo(71.0);
        assertThat((Double) points.get(0).get("ageMonths")).as("6 个多月")
                .isCloseTo(6.3, within(0.1));
    }

    /**
     * 男童表单独一条断言。
     *
     * <p>另一条曲线测试用的是 {@code addChild} 造的 female 档案，只覆盖了女童表；
     * 男童三组数值（{@code BOYS_HEIGHT} / {@code BOYS_WEIGHT}）此前没有任何接口级校验，
     * 抄错一位小数、或 {@code of()} 里 male/female 分支写反，都能安静地测过去。
     */
    @Test
    @DisplayName("曲线：男童档案拿男童表（身高首行 47.6 / 51.2 / 54.8、体重 2.8 / 3.5 / 4.2）")
    void seriesBoysReference() throws Exception {
        String token = login("gr-owner-13", PHONE_BASE + "017");
        long familyId = createFamily(token, "男童曲线家");
        // addChild 固定造 female，这里走接口建 male：顺带覆盖"性别输入 → 归一 → 选表"整条路
        long childId = JsonPath.<Number>read(callAuth(
                post("/api/families/" + familyId + "/children"), token,
                "{\"name\":\"虎子\",\"gender\":\"male\",\"birthday\":\"" + BIRTHDAY + "\"}"),
                "$.data.childId").longValue();
        String path = growthPath(familyId, childId);
        callAuth(post(path), token, "{\"measuredOn\":\"2025-06-01\",\"heightCm\":51.2,\"weightKg\":3.5}");

        String height = callAuth(get(path + "/series?metric=height"), token, null);
        assertThat(JsonPath.<String>read(height, "$.data.reference.source")).contains("WS/T 423");
        assertThat(JsonPath.<Double>read(height, "$.data.reference.p3[0]")).as("男童身高 0 月 P3")
                .isEqualTo(47.6);
        assertThat(JsonPath.<Double>read(height, "$.data.reference.p50[0]")).as("男童身高 0 月 P50")
                .isEqualTo(51.2);
        assertThat(JsonPath.<Double>read(height, "$.data.reference.p97[0]")).as("男童身高 0 月 P97")
                .isEqualTo(54.8);
        assertThat(JsonPath.<List<Object>>read(height, "$.data.reference.ageMonths"))
                .as("与女童表共用同一条横轴").hasSize(44);

        String weight = callAuth(get(path + "/series?metric=weight"), token, null);
        assertThat(JsonPath.<Double>read(weight, "$.data.reference.p3[0]")).as("男童体重 0 月 P3")
                .isEqualTo(2.8);
        assertThat(JsonPath.<Double>read(weight, "$.data.reference.p50[0]")).as("男童体重 0 月 P50")
                .isEqualTo(3.5);
        assertThat(JsonPath.<Double>read(weight, "$.data.reference.p97[0]")).as("男童体重 0 月 P97")
                .isEqualTo(4.2);
    }

    @Test
    @DisplayName("曲线：体重单位 kg；头围没有参考线；性别未知没有参考线；metric 非法 1045")
    void seriesWithoutReference() throws Exception {
        String token = login("gr-owner-11", PHONE_BASE + "014");
        long familyId = createFamily(token, "无参考家");
        long childId = addChild(familyId, token, "朵朵");
        String path = growthPath(familyId, childId);
        callAuth(post(path), token,
                "{\"measuredOn\":\"2026-01-10\",\"heightCm\":73.0,\"weightKg\":8.8,\"headCm\":44.5}");

        String weight = callAuth(get(path + "/series?metric=weight"), token, null);
        assertThat(JsonPath.<String>read(weight, "$.data.unit")).isEqualTo("kg");
        assertThat(JsonPath.<Double>read(weight, "$.data.reference.p50[0]")).as("女童体重表首行 P50")
                .isEqualTo(3.3);
        assertThat(JsonPath.<Double>read(weight, "$.data.points[0].value")).isEqualTo(8.8);

        // 头围：国标按月头围本版没接入 → reference 为 null，但自家点照画
        String head = callAuth(get(path + "/series?metric=head"), token, null);
        assertThat(JsonPath.<Object>read(head, "$.data.reference")).isNull();
        assertThat(JsonPath.<Double>read(head, "$.data.points[0].value")).isEqualTo(44.5);

        assertThat(codeOf(callExpect(get(path + "/series?metric=bmi"), 400, token, null)))
                .isEqualTo(1045);
        assertThat(codeOf(callExpect(get(path + "/series"), 400, token, null)))
                .as("不传 metric 也不能默认成身高").isEqualTo(1045);

        // 性别未知：一张表都不给
        long unknownChild = JsonPath.<Number>read(callAuth(
                post("/api/families/" + familyId + "/children"), token,
                "{\"name\":\"保密\",\"gender\":\"unknown\",\"birthday\":\"2025-09-01\"}"),
                "$.data.childId").longValue();
        String unknownPath = growthPath(familyId, unknownChild);
        callAuth(post(unknownPath), token, "{\"measuredOn\":\"2026-01-05\",\"heightCm\":66.0}");
        String unknown = callAuth(get(unknownPath + "/series?metric=height"), token, null);
        assertThat(JsonPath.<Object>read(unknown, "$.data.reference")).isNull();
        assertThat(JsonPath.<List<Object>>read(unknown, "$.data.points")).hasSize(1);
    }

    @Test
    @DisplayName("曲线空态：一条记录都没有时 points 是空数组，reference 仍在")
    void emptySeries() throws Exception {
        String token = login("gr-owner-12", PHONE_BASE + "015");
        long familyId = createFamily(token, "空曲线家");
        long childId = addChild(familyId, token, "朵朵");

        String series = callAuth(get(growthPath(familyId, childId) + "/series?metric=height"), token, null);
        assertThat(JsonPath.<List<Object>>read(series, "$.data.points")).isEmpty();
        assertThat(JsonPath.<Object>read(series, "$.data.reference")).isNotNull();
    }

    private static int codeOf(String body) {
        return JsonPath.<Number>read(body, "$.code").intValue();
    }
}
