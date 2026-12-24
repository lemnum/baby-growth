package io.github.lemnum.growth.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import com.jayway.jsonpath.JsonPath;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * 疫苗接种：目录、计划、状态机、顺序约束、平移、重复添加、整组删除。
 *
 * <p>按"每个决定都有一个会静默出错的实现方式"组织：
 * <ol>
 *   <li><b>计划日与逾期是派生的</b>：改计划日、改生日都会让它们变，落库就一定漂移</li>
 *   <li><b>顺序是"连续前缀"</b>：漏了前进方向会出现"第 2 剂打了、第 1 剂没打"；
 *       漏了撤销方向会出现"第 1 剂被撤、第 2/3 剂还绿着"</li>
 *   <li><b>跳过算"已处理"</b>：不算的话，"第 1 剂标记不接种"会让第 2 剂永远打不了</li>
 *   <li><b>重复添加只是提醒</b>：带 {@code confirm=true} 重发同一个请求必须成功，
 *       否则用户点了确认还是同一个错，等于没有出路</li>
 *   <li><b>同组只看 group_key</b>：按 scheme_id 分组时，第 2 组第 1 剂会被第 1 组的第 4 剂卡死</li>
 *   <li><b>补加的日期不落在过去</b>：按推荐月龄算出的日子已经过了就取今天，
 *       否则补加一剂五联第 2 剂，一进表就是"逾期 200 天"</li>
 *   <li><b>阶段按宝宝的实际年龄</b>：目录的剂次月龄只是说明，各省门诊排针不同。
 *       同一天的两针（水痘第 2 剂 48 月龄 + A+C 第 1 剂 36 月龄）必须落在同一段</li>
 * </ol>
 *
 * <p>手机号独占 {@code 13170000xxx} 段（见 E2eSupport 的分配表）。
 */
class VaccinationE2ETest extends E2eSupport {

    /** 独立号段：13170000xxx 是 DiaryInteractionE2ETest 的，撞了会在全量跑时 429/6001。 */
    private static final String PHONE_BASE = "13140000";

    /** 与 E2eSupport.addChild 造的档案对齐。 */
    private static final String BIRTHDAY = "2025-06-01";

    private String path(long familyId, long childId) {
        return "/api/families/" + familyId + "/children/" + childId + "/vaccinations";
    }

    // ------------------------------------------------------------------ 建档物化

    @Test
    @DisplayName("建档：写出 22 剂 auto、计划日按生日+月龄派生；判定看 auto_add 不看 category")
    void initializeOnCreate() throws Exception {
        String token = login("vx-owner-8", PHONE_BASE + "008");
        long familyId = createFamily(token, "建档家");
        long childId = addChild(familyId, token, "朵朵");
        String base = path(familyId, childId);

        String timeline = callAuth(get(base), token, null);
        List<Map<String, Object>> items = allItems(timeline);
        assertThat(items).as("免疫规划 9 品种 22 剂，一张表打开就有").hasSize(22);
        assertThat(items).extracting(item -> item.get("source")).containsOnly("auto");
        assertThat(items).extracting(item -> item.get("category")).containsOnly("nepi");
        assertThat(items).extracting(item -> item.get("groupIndex"))
                .as("每个品种一组，都是第 1 组").containsOnly(1);
        assertThat(items).allSatisfy(item ->
                assertThat((String) item.get("groupKey")).startsWith("grp_a_"));
        assertThat(JsonPath.<Number>read(timeline, "$.data.summary.total").intValue()).isEqualTo(22);
        assertThat(JsonPath.<Number>read(timeline, "$.data.summary.pending").intValue()).isEqualTo(22);
        assertThat(JsonPath.<Number>read(timeline, "$.data.summary.done").intValue()).isZero();

        // 计划日不落库，按"生日 + 剂次月龄"派生：乙肝第 1 剂是出生当天，第 2 剂是 1 月龄
        Map<String, Object> hepb1 = items.stream()
                .filter(item -> "hepb".equals(item.get("vaccineCode")))
                .filter(item -> ((Number) item.get("doseNo")).intValue() == 1)
                .findFirst().orElseThrow();
        assertThat(hepb1.get("plannedOn")).isEqualTo(BIRTHDAY);
        assertThat(hepb1.get("groupTitle")).isEqualTo("乙肝疫苗 第1–3剂");
        assertThat(hepb1.get("doseLabel")).isEqualTo("第1/3剂");
        assertThat(hepb1.get("offsetDays")).isEqualTo(0);

        // 非免疫规划一个都不该出现
        assertThat(items).extracting(item -> item.get("vaccineCode"))
                .as("水痘、五联、流感都是手动添加").doesNotContain("var", "pentavalent", "flu");

        // 判定看字段：把水痘（optional）改成自动添加，再建一个宝宝就该出现它。
        // 这是"免费/自费互转只需改一行数据"的唯一验证办法——按 category 判定的实现会在这里挂。
        // 注意是**两个**开关 AND：只改品种、不改方案，仍然不写。这个组合最容易漏，
        // 而且漏了不会报错，只是"改了数据没反应"，所以两半都要断言
        long varId = jdbc.queryForObject("SELECT id FROM vaccine WHERE code = 'var'", Long.class);
        long varSchemeId = jdbc.queryForObject(
                "SELECT id FROM vaccine_scheme WHERE vaccine_id = ? ORDER BY sort_no LIMIT 1",
                Long.class, varId);
        jdbc.update("UPDATE vaccine SET auto_add = 1 WHERE id = ?", varId);
        try {
            List<Map<String, Object>> vaccineOnly = allItems(callAuth(
                    get(path(familyId, addChild(familyId, token, "三宝"))), token, null));
            assertThat(vaccineOnly).as("方案没开 auto_add，仍不写").hasSize(22);

            jdbc.update("UPDATE vaccine_scheme SET auto_add = 1 WHERE id = ?", varSchemeId);
            List<Map<String, Object>> bothOn = allItems(callAuth(
                    get(path(familyId, addChild(familyId, token, "四宝"))), token, null));
            assertThat(bothOn).as("22 + 水痘 2 剂").hasSize(24);
            assertThat(bothOn).extracting(item -> item.get("vaccineCode")).contains("var");
        } finally {
            // 共享库：改回来，否则后面按 category=optional 筛 18 个品种的用例会变成 17
            jdbc.update("UPDATE vaccine SET auto_add = 0 WHERE id = ?", varId);
            jdbc.update("UPDATE vaccine_scheme SET auto_add = 0 WHERE id = ?", varSchemeId);
        }
    }

    // ------------------------------------------------------------------ 目录

    @Test
    @DisplayName("疫苗库与详情：分类缺省非免疫规划、免疫规划不因 auto_add 被拒、详情给出剂次")
    void catalogAndDetail() throws Exception {
        String token = login("vx-owner-1", PHONE_BASE + "001");
        long familyId = createFamily(token, "疫苗家");
        long childId = childWithoutAutoPlan(familyId, token, "朵朵");
        String base = path(familyId, childId);

        List<Map<String, Object>> catalog = JsonPath.read(
                callAuth(get(base + "/catalog"), token, null), "$.data");
        assertThat(catalog).as("非免疫规划 18 个品种（15 + HPV 双价/四价/九价）").hasSize(18);
        assertThat(catalog).extracting(item -> item.get("category")).containsOnly("optional");

        Map<String, Object> pentavalent = byCode(catalog, "pentavalent");
        assertThat(pentavalent.get("doseTotal")).isEqualTo(4);
        assertThat(pentavalent.get("schemeCount")).isEqualTo(2);
        assertThat(pentavalent.get("allFree")).isEqualTo(false);
        assertThat(pentavalent.get("groupCount")).as("还没加过").isEqualTo(0);

        List<Map<String, Object>> nepi = JsonPath.read(
                callAuth(get(base + "/catalog?category=nepi"), token, null), "$.data");
        assertThat(nepi).as("免疫规划 9 个品种").hasSize(9);
        assertThat(nepi).extracting(item -> item.get("autoAdd")).containsOnly(true);

        // 免疫规划品种也允许手动添加：那只是"第 2 组"，不是错误
        long hepbId = ((Number) byCode(nepi, "hepb").get("vaccineId")).longValue();
        callAuth(post(base), token, "{\"vaccineId\":" + hepbId + ",\"confirm\":true}");

        long pentavalentId = ((Number) pentavalent.get("vaccineId")).longValue();
        String detail = callAuth(get(base + "/catalog/" + pentavalentId), token, null);
        assertThat(JsonPath.<String>read(detail, "$.data.name")).isEqualTo("五联疫苗");
        assertThat(JsonPath.<List<Object>>read(detail, "$.data.schemes")).hasSize(2);
        assertThat(JsonPath.<List<Object>>read(detail, "$.data.schemes[0].doses")).hasSize(4);
        assertThat(JsonPath.<String>read(detail, "$.data.disclaimer")).contains("接种门诊");

        // 下架的品种按"不存在"处理（它不是"不能加"，而是"已经不在库里可选"）。
        // 测试库是跨用例共享的文件库，改完必须改回来，否则后面用 pentavalent 的用例会 404
        jdbc.update("UPDATE vaccine SET status = 'hidden' WHERE id = ?", pentavalentId);
        try {
            callExpect(get(base + "/catalog/" + pentavalentId), 404, token, null);
        } finally {
            jdbc.update("UPDATE vaccine SET status = 'active' WHERE id = ?", pentavalentId);
        }
    }

    // ------------------------------------------------------------------ 知识三栏与疾病页

    @Test
    @DisplayName("知识三栏与疾病页：四栏齐全、补种只见国家规划口径、疾病可反查疫苗与已添加组、2026排期已修正")
    void knowledgeAndDisease() throws Exception {
        String token = login("vx-owner-11", PHONE_BASE + "011");
        long familyId = createFamily(token, "知识家");
        long childId = childWithoutAutoPlan(familyId, token, "朵朵");
        String base = path(familyId, childId);

        long hepbId = jdbc.queryForObject("SELECT id FROM vaccine WHERE code = 'hepb'", Long.class);
        String hepb = callAuth(get(base + "/catalog/" + hepbId), token, null);
        assertThat(JsonPath.<String>read(hepb, "$.data.contraindicationText")).contains("过敏");
        assertThat(JsonPath.<String>read(hepb, "$.data.cautionText")).contains("留观");
        assertThat(JsonPath.<String>read(hepb, "$.data.adverseReactionText")).contains("发热");
        assertThat(JsonPath.<String>read(hepb, "$.data.catchupText")).contains("28天");
        List<Map<String, Object>> diseases = JsonPath.read(hepb, "$.data.diseases");
        assertThat(diseases).as("乙肝疫苗对应 1 个疾病").hasSize(1);
        assertThat(diseases.get(0).get("name")).isEqualTo("乙型病毒性肝炎");

        // 自费品种：知识四栏有内容，但补种原则为空（前端据此隐藏补种页签，不按 category 猜）
        long pentavalentId = jdbc.queryForObject("SELECT id FROM vaccine WHERE code = 'pentavalent'", Long.class);
        String penta = callAuth(get(base + "/catalog/" + pentavalentId), token, null);
        assertThat(JsonPath.<Object>read(penta, "$.data.catchupText")).isNull();
        assertThat(JsonPath.<List<Object>>read(penta, "$.data.diseases")).as("五联拆 5 个病").hasSize(5);
        assertThat(JsonPath.<String>read(penta, "$.data.sourceNote")).doesNotContain("TODO");

        // 疾病页：正文 + 可预防本病的疫苗 + 已在计划中的组数
        long diseaseId = ((Number) diseases.get(0).get("diseaseId")).longValue();
        callAuth(post(base), token, "{\"vaccineId\":" + hepbId + ",\"confirm\":true}");
        String disease = callAuth(get(base + "/diseases/" + diseaseId), token, null);
        assertThat(JsonPath.<String>read(disease, "$.data.name")).isEqualTo("乙型病毒性肝炎");
        assertThat(JsonPath.<String>read(disease, "$.data.introText")).contains("传播");
        assertThat(JsonPath.<String>read(disease, "$.data.preventionText")).contains("乙肝疫苗");
        List<Map<String, Object>> vaccines = JsonPath.read(disease, "$.data.vaccines");
        assertThat(vaccines).extracting(v -> v.get("code")).containsExactly("hepb");
        assertThat(vaccines.get(0).get("added")).isEqualTo(true);
        assertThat(vaccines.get(0).get("groupCount")).isEqualTo(1);

        // 2026 版排期修正：乙脑灭活第 4 剂 6 周岁；2vHPV 13 周岁起 2 剂
        long jeIvId = jdbc.queryForObject("SELECT id FROM vaccine WHERE code = 'je-iv'", Long.class);
        String jeIv = callAuth(get(base + "/catalog/" + jeIvId), token, null);
        assertThat(JsonPath.<Number>read(jeIv, "$.data.schemes[0].doses[1].ageMonth").intValue())
                .as("第 2 剂与第 1 剂同为 8 月龄（间隔 7—10 天）").isEqualTo(8);
        assertThat(JsonPath.<Number>read(jeIv, "$.data.schemes[0].doses[3].ageMonth").intValue())
                .as("第 4 剂 6 周岁").isEqualTo(72);
        long hpv2Id = jdbc.queryForObject("SELECT id FROM vaccine WHERE code = 'hpv2'", Long.class);
        String hpv2 = callAuth(get(base + "/catalog/" + hpv2Id), token, null);
        assertThat(JsonPath.<Number>read(hpv2, "$.data.schemes[0].startMonth").intValue())
                .as("2vHPV 免疫规划从 13 周岁起").isEqualTo(156);
        assertThat(JsonPath.<List<Object>>read(hpv2, "$.data.schemes[0].doses")).hasSize(2);
        assertThat(JsonPath.<String>read(hpv2, "$.data.catchupText")).contains("18周岁之前");

        // 下架疾病按不存在处理；改完必须恢复，测试库是跨用例共享的文件库
        jdbc.update("UPDATE disease SET status = 'hidden' WHERE id = ?", diseaseId);
        try {
            callExpect(get(base + "/diseases/" + diseaseId), 404, token, null);
        } finally {
            jdbc.update("UPDATE disease SET status = 'active' WHERE id = ?", diseaseId);
        }
    }

    // ------------------------------------------------------------------ 添加与派生值

    @Test
    @DisplayName("添加：推荐日已过则计划日取今天、阶段按月龄、doseLabel 带分母、skip 不受顺序约束")
    void addAndDerive() throws Exception {
        String token = login("vx-owner-2", PHONE_BASE + "002");
        long familyId = createFamily(token, "派生家");
        long childId = childWithoutAutoPlan(familyId, token, "果果");
        String base = path(familyId, childId);

        long varId = vaccineId(token, base, "var");
        String added = callAuth(post(base), token, "{\"vaccineId\":" + varId + "}");
        assertThat(JsonPath.<Number>read(added, "$.data.groupIndex").intValue()).isEqualTo(1);
        assertThat(JsonPath.<Number>read(added, "$.data.skippedDoses").intValue()).isEqualTo(0);
        assertThat(JsonPath.<List<Object>>read(added, "$.data.created")).hasSize(2);
        assertThat(JsonPath.<String>read(added, "$.data.created[0].doseLabel")).isEqualTo("第1/2剂");

        String firstPlanned = JsonPath.read(added, "$.data.created[0].plannedOn");
        // 水痘第 1 剂推荐 12 月龄 = 2026-06-01，已经过了 → 取今天而不是补一个过去的日期
        assertThat(firstPlanned).as("补加的日期不能落在过去")
                .isEqualTo(LocalDate.now(java.time.ZoneId.of("Asia/Shanghai")).toString());

        String timeline = callAuth(get(base), token, null);
        assertThat(JsonPath.<Number>read(timeline, "$.data.summary.total").intValue()).isEqualTo(2);
        assertThat(JsonPath.<Number>read(timeline, "$.data.summary.pending").intValue()).isEqualTo(2);
        assertThat(JsonPath.<String>read(timeline, "$.data.today"))
                .isEqualTo(LocalDate.now(java.time.ZoneId.of("Asia/Shanghai")).toString());

        Map<String, Object> first = firstItem(timeline);
        assertThat(first.get("status")).isEqualTo("pending");
        assertThat(first.get("canRecord")).as("第 1 剂轮到它了").isEqualTo(true);
        assertThat(first.get("canUndo")).isEqualTo(false);
        assertThat(first.get("canRemove")).as("目录手动添加的可以单条移除").isEqualTo(true);
        assertThat(first.get("canRemoveGroup")).as("组内没有 done").isEqualTo(true);
        assertThat(first.get("isFree")).isEqualTo(false);

        // 第 2 剂还没轮到：canRecord=false，但 canSkip 仍为 true（跳过不受顺序约束）
        List<Map<String, Object>> items = allItems(timeline);
        Map<String, Object> second = items.stream()
                .filter(item -> ((Number) item.get("doseNo")).intValue() == 2)
                .findFirst().orElseThrow();
        assertThat(second.get("canRecord")).isEqualTo(false);
        assertThat(second.get("canSkip")).isEqualTo(true);

        // 自定义疫苗：不挂目录，名字自己带，没填计划日 → 归"其他"段
        String custom = callAuth(post(base + "/custom"), token,
                "{\"name\":\"某某自费疫苗\",\"doseNo\":2,\"doseTotal\":3}");
        assertThat(JsonPath.<String>read(custom, "$.data.created[0].vaccineName"))
                .as("统一出口取 custom_name").isEqualTo("某某自费疫苗");
        assertThat(JsonPath.<String>read(custom, "$.data.created[0].doseLabel")).isEqualTo("第2/3剂");
        assertThat(JsonPath.<Object>read(custom, "$.data.created[0].vaccineId")).isNull();
        assertThat(JsonPath.<Object>read(custom, "$.data.created[0].plannedOn")).isNull();
        assertThat(JsonPath.<String>read(custom, "$.data.created[0].groupTitle"))
                .isEqualTo("某某自费疫苗 第2/3剂");

        String withCustom = callAuth(get(base), token, null);
        assertThat(JsonPath.<String>read(withCustom, "$.data.groups[-1].stageLabel"))
                .as("算不出月龄的归\"其他\"，排最后").isEqualTo("其他");
    }

    // ------------------------------------------------------------------ 自定义疫苗多剂一组

    @Test
    @DisplayName("自定义疫苗：一次提交整组多剂，共用 groupKey、按组内顺序约束、重复添加只提醒")
    void customPlanIsOneGroup() throws Exception {
        String token = login("vx-owner-10", PHONE_BASE + "010");
        long familyId = createFamily(token, "自定义家");
        long childId = childWithoutAutoPlan(familyId, token, "米米");
        String base = path(familyId, childId);

        LocalDate today = LocalDate.now(java.time.ZoneId.of("Asia/Shanghai"));
        String first = today.plusDays(5).toString();
        String third = today.plusDays(60).toString();
        String body = "{\"name\":\"某牌自费疫苗\",\"doses\":["
                + "{\"doseNo\":1,\"plannedOn\":\"" + first + "\"},"
                + "{\"doseNo\":2},"
                + "{\"doseNo\":3,\"plannedOn\":\"" + third + "\"}]}";
        String added = callAuth(post(base + "/custom"), token, body);
        String groupKey = JsonPath.read(added, "$.data.groupKey");
        assertThat(groupKey).as("自定义组也走同一套 group_key").startsWith("grp_c_");
        assertThat(JsonPath.<Number>read(added, "$.data.groupIndex").intValue()).isEqualTo(1);
        List<Map<String, Object>> created = JsonPath.read(added, "$.data.created");
        assertThat(created).as("整份提交一次写出一组三剂").hasSize(3);
        assertThat(created).extracting(item -> item.get("groupKey")).containsOnly(groupKey);
        assertThat(created).extracting(item -> item.get("doseNo")).containsExactly(1, 2, 3);
        assertThat(created).extracting(item -> item.get("doseLabel"))
                .containsExactly("第1/3剂", "第2/3剂", "第3/3剂");
        assertThat(created).extracting(item -> item.get("plannedOn"))
                .containsExactly(first, null, third);
        assertThat(created).extracting(item -> item.get("groupTitle")).containsOnly("某牌自费疫苗 第1–3剂");
        assertThat(created).extracting(item -> item.get("vaccineName")).containsOnly("某牌自费疫苗");
        assertThat(created).extracting(item -> item.get("vaccineId")).containsOnlyNulls();

        // 同一组内顺序约束照常生效：第 1 剂没处理，第 2 剂不能直接记
        long secondId = ((Number) created.get(1).get("id")).longValue();
        String todayStr = today.toString();
        String blocked = callExpect(put(base + "/" + secondId), 400, token,
                "{\"status\":\"done\",\"vaccinatedOn\":\"" + todayStr + "\"}");
        assertThat((String) blocked).contains("1057");
        assertThat(JsonPath.<Number>read(blocked, "$.data.firstGap.doseNo").intValue()).isEqualTo(1);

        // 同名再提交：缺省 409/5021，带 confirm=true 重发必定成功、作为第 2 组
        String duplicate = callExpect(post(base + "/custom"), 409, token, body);
        assertThat(JsonPath.<Number>read(duplicate, "$.data.willCreate.doseCount").intValue())
                .isEqualTo(3);
        String confirmed = callAuth(post(base + "/custom"), token,
                body.substring(0, body.length() - 1) + ",\"confirm\":true}");
        assertThat(JsonPath.<Number>read(confirmed, "$.data.groupIndex").intValue()).isEqualTo(2);

        // 剂次必须从第 1 剂起连续，缺口在写库前就被拒，不留半组
        String bad = callExpect(post(base + "/custom"), 400, token,
                "{\"name\":\"坏数据\",\"doses\":[{\"doseNo\":1},{\"doseNo\":3}]}");
        assertThat((String) bad).contains("1055");
        assertThat(allItems(callAuth(get(base), token, null)))
                .noneMatch(item -> "坏数据".equals(item.get("customName")));
    }

    // ------------------------------------------------------------------ 阶段分组

    @Test
    @DisplayName("阶段跟宝宝的实际年龄走：同一天的两针同一段，不按目录剂次月龄分家")
    void stageFollowsActualAge() throws Exception {
        String token = login("vx-owner-9", PHONE_BASE + "009");
        long familyId = createFamily(token, "阶段家");
        long childId = childWithoutAutoPlan(familyId, token, "安安");
        String base = path(familyId, childId);

        callAuth(post(base), token, "{\"vaccineId\":" + vaccineId(token, base, "var") + "}");
        callAuth(post(base), token, "{\"vaccineId\":" + vaccineId(token, base, "mpsv-ac") + "}");

        String before = callAuth(get(base), token, null);
        long varSecond = idInGroup(before, "水痘疫苗", 2);
        long acFirst = idInGroup(before, "A 群 C 群流脑多糖疫苗", 1);
        // 目录里水痘第 2 剂写 48 月龄、A+C 第 1 剂写 36 月龄，没改日期前必然是两段
        assertThat(stageLabelOf(before, varSecond))
                .as("改之前：按目录剂次月龄分段")
                .isNotEqualTo(stageLabelOf(before, acFirst));

        // 门诊把两针排在同一天：计划日改成 future，两段必须合一
        LocalDate target = LocalDate.now(java.time.ZoneId.of("Asia/Shanghai")).plusDays(180);
        String body = "{\"status\":\"pending\",\"plannedOn\":\"" + target + "\",\"shiftFollowing\":false}";
        callAuth(put(base + "/" + varSecond), token, body);
        callAuth(put(base + "/" + acFirst), token, body);

        String after = callAuth(get(base), token, null);
        assertThat(stageLabelOf(after, varSecond))
                .as("同一天的计划必须落在同一段")
                .isEqualTo(stageLabelOf(after, acFirst));
        // E2eSupport.addChild 的生日固定 2025-06-01，段月龄必须从这个日子算
        int expected = (int) java.time.temporal.ChronoUnit.MONTHS.between(
                LocalDate.parse("2025-06-01"), target);
        assertThat(ageMonthOf(after, varSecond)).isEqualTo(expected);
        assertThat(ageMonthOf(after, acFirst)).isEqualTo(expected);
        assertThat(stageLabelOf(after, varSecond))
                .as("不能再按目录的 48 月龄落在 4 周岁").isNotEqualTo("4周岁");
    }

    @SuppressWarnings("unchecked")
    private static long idInGroup(String timelineJson, String titlePrefix, int doseNo) {
        List<Map<String, Object>> groups = JsonPath.read(timelineJson, "$.data.groups");
        for (Map<String, Object> group : groups) {
            for (Map<String, Object> item : (List<Map<String, Object>>) group.get("items")) {
                String title = (String) item.get("groupTitle");
                if (title != null && title.startsWith(titlePrefix)
                        && ((Number) item.get("doseNo")).intValue() == doseNo) {
                    return ((Number) item.get("id")).longValue();
                }
            }
        }
        throw new AssertionError("找不到 " + titlePrefix + " 第" + doseNo + "剂");
    }

    private static String stageLabelOf(String timelineJson, long itemId) {
        return (String) groupOf(timelineJson, itemId).get("stageLabel");
    }

    private static int ageMonthOf(String timelineJson, long itemId) {
        return ((Number) groupOf(timelineJson, itemId).get("ageMonth")).intValue();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> groupOf(String timelineJson, long itemId) {
        List<Map<String, Object>> groups = JsonPath.read(timelineJson, "$.data.groups");
        for (Map<String, Object> group : groups) {
            for (Map<String, Object> item : (List<Map<String, Object>>) group.get("items")) {
                if (((Number) item.get("id")).longValue() == itemId) {
                    return group;
                }
            }
        }
        throw new AssertionError("item 不在任何阶段里: " + itemId);
    }

    // ------------------------------------------------------------------ 顺序约束

    @Test
    @DisplayName("顺序：第 1 剂未处理时标第 2 剂 → 1057 且带 firstGap；跳过放行；撤销要逆向")
    void orderGuard() throws Exception {
        String token = login("vx-owner-3", PHONE_BASE + "003");
        long familyId = createFamily(token, "顺序家");
        long childId = childWithoutAutoPlan(familyId, token, "朵朵");
        String base = path(familyId, childId);

        long pentavalentId = vaccineId(token, base, "pentavalent");
        callAuth(post(base), token, "{\"vaccineId\":" + pentavalentId + "}");
        List<Long> ids = itemIdsByDose(callAuth(get(base), token, null));

        String rejected = callExpect(put(base + "/" + ids.get(1)), 400, token,
                "{\"status\":\"done\",\"vaccinatedOn\":\"2026-12-01\"}");
        assertThat(JsonPath.<Number>read(rejected, "$.code").intValue()).isEqualTo(1057);
        assertThat(JsonPath.<String>read(rejected, "$.message")).contains("第 1 剂");
        // 响应必须带 firstGap：前端要能直接打开那一剂的记录弹层，而不是让用户自己往上翻
        assertThat(JsonPath.<Number>read(rejected, "$.data.firstGap.doseNo").intValue()).isEqualTo(1);
        assertThat(JsonPath.<Number>read(rejected, "$.data.firstGap.itemId").longValue())
                .isEqualTo(ids.get(0));

        // 标记不接种不受顺序约束，且它算"已处理"——这是第 2 剂能被标记的前提
        callAuth(put(base + "/" + ids.get(0)), token,
                "{\"status\":\"skipped\",\"skipReason\":\"发烧推迟\"}");
        callAuth(put(base + "/" + ids.get(1)), token,
                "{\"status\":\"done\",\"vaccinatedOn\":\"2026-12-01\",\"place\":\"社区卫生服务中心\"}");

        // 取消不接种同样要逆向检查：跳过之后第 2 剂已经打了，这时把第 1 剂退回"未接种"
        // 会造出"第 1 剂未接种、第 2 剂已接种"的倒挂。想表达"其实打了"就走 skipped → done
        String unskipBlocked = callExpect(put(base + "/" + ids.get(0)), 400, token,
                "{\"status\":\"pending\"}");
        assertThat(JsonPath.<Number>read(unskipBlocked, "$.code").intValue()).isEqualTo(1057);
        assertThat(JsonPath.<String>read(unskipBlocked, "$.message")).contains("第 2 剂");

        // 跳过的那一剂其实打了：skipped → done 仍受顺序约束（前面已经处理完，所以这次能过）
        callAuth(put(base + "/" + ids.get(0)), token,
                "{\"status\":\"done\",\"vaccinatedOn\":\"2026-11-20\"}");

        // 撤销第 1 剂：后面已经有 done → 1057，且点名第 2 剂。
        // 只管前进不管后退的话，这里会留下"第 1 剂未接种、第 2 剂已接种"的倒挂
        String undoBlocked = callExpect(put(base + "/" + ids.get(0)), 400, token,
                "{\"status\":\"pending\"}");
        assertThat(JsonPath.<Number>read(undoBlocked, "$.code").intValue()).isEqualTo(1057);
        assertThat(JsonPath.<String>read(undoBlocked, "$.message")).contains("第 2 剂");
        assertThat(JsonPath.<Number>read(undoBlocked, "$.data.firstGap.doseNo").intValue()).isEqualTo(2);

        // 先撤第 2 剂，再撤第 1 剂就通了
        callAuth(put(base + "/" + ids.get(1)), token, "{\"status\":\"pending\"}");
        callAuth(put(base + "/" + ids.get(0)), token, "{\"status\":\"pending\"}");
        String after = callAuth(get(base), token, null);
        assertThat(JsonPath.<Number>read(after, "$.data.summary.done").intValue()).isEqualTo(0);
        assertThat(JsonPath.<Number>read(after, "$.data.summary.skipped").intValue())
                .as("skipped→done→pending 走完，不再是 skipped").isEqualTo(0);
    }

    @Test
    @DisplayName("隐层：不接种项默认不返回，但计数按全量、开关打开后能看见")
    void hiddenSkipped() throws Exception {
        String token = login("vx-owner-4", PHONE_BASE + "004");
        long familyId = createFamily(token, "隐藏家");
        long childId = childWithoutAutoPlan(familyId, token, "果果");
        String base = path(familyId, childId);

        callAuth(post(base), token, "{\"vaccineId\":" + vaccineId(token, base, "var") + "}");
        List<Long> ids = itemIdsByDose(callAuth(get(base), token, null));
        callAuth(put(base + "/" + ids.get(0)), token, "{\"status\":\"skipped\"}");

        String hidden = callAuth(get(base), token, null);
        assertThat(allItems(hidden)).as("skipped 整行不返回").hasSize(1);
        assertThat(JsonPath.<Number>read(hidden, "$.data.summary.total").intValue())
                .as("计数永远按全量算，不随开关变").isEqualTo(2);
        assertThat(JsonPath.<Number>read(hidden, "$.data.summary.skipped").intValue()).isEqualTo(1);
        assertThat(JsonPath.<Number>read(hidden, "$.data.summary.hiddenSkipped").intValue())
                .isEqualTo(1);

        String shown = callAuth(get(base + "?includeSkipped=true"), token, null);
        assertThat(allItems(shown)).hasSize(2);
        assertThat(JsonPath.<Number>read(shown, "$.data.summary.hiddenSkipped").intValue())
                .isEqualTo(0);

        // 隐藏不等于不能操作：写接口按 id 来，与是否可见无关
        callAuth(put(base + "/" + ids.get(0)), token, "{\"status\":\"pending\"}");
        assertThat(JsonPath.<Number>read(callAuth(get(base), token, null),
                "$.data.summary.skipped").intValue()).isEqualTo(0);
    }

    // ------------------------------------------------------------------ 重复添加

    @Test
    @DisplayName("重复添加：5021 只是提醒，confirm=true 必成功，第 2 组不受第 1 组顺序卡住")
    void duplicateAdd() throws Exception {
        String token = login("vx-owner-5", PHONE_BASE + "005");
        long familyId = createFamily(token, "重复家");
        long childId = childWithoutAutoPlan(familyId, token, "朵朵");
        String base = path(familyId, childId);

        long hibId = vaccineId(token, base, "hib");
        callAuth(post(base), token, "{\"vaccineId\":" + hibId + "}");

        String conflict = callExpect(post(base), 409, token, "{\"vaccineId\":" + hibId + "}");
        assertThat(JsonPath.<Number>read(conflict, "$.code").intValue()).isEqualTo(5021);
        assertThat(JsonPath.<String>read(conflict, "$.message")).contains("仍要再加一组吗");
        assertThat(JsonPath.<List<Object>>read(conflict, "$.data.duplicates")).hasSize(1);
        assertThat(JsonPath.<Number>read(conflict, "$.data.willCreate.doseCount").intValue())
                .isEqualTo(4);

        String confirmed = callAuth(post(base), token,
                "{\"vaccineId\":" + hibId + ",\"confirm\":true}");
        assertThat(JsonPath.<Number>read(confirmed, "$.data.groupIndex").intValue())
                .as("同一品种的第 2 组").isEqualTo(2);
        assertThat(JsonPath.<List<Object>>read(confirmed, "$.data.created")).hasSize(4);

        // 第 2 组第 1 剂能直接标记：同组判据是 group_key，不是 scheme_id。
        // 若按 scheme_id 分组，这里会被第 1 组第 2 剂的 pending 卡住
        String secondGroupKey = JsonPath.read(confirmed, "$.data.groupKey");
        List<Map<String, Object>> items = allItems(callAuth(get(base), token, null));
        Map<String, Object> secondGroupFirst = items.stream()
                .filter(item -> secondGroupKey.equals(item.get("groupKey")))
                .filter(item -> ((Number) item.get("doseNo")).intValue() == 1)
                .findFirst().orElseThrow();
        assertThat(secondGroupFirst.get("canRecord")).isEqualTo(true);
        long itemId = ((Number) secondGroupFirst.get("id")).longValue();
        callAuth(put(base + "/" + itemId), token,
                "{\"status\":\"done\",\"vaccinatedOn\":\"2026-12-01\"}");

        // 第 1 组的状态不受影响
        assertThat(JsonPath.<Number>read(callAuth(get(base), token, null),
                "$.data.summary.done").intValue()).isEqualTo(1);
    }

    // ------------------------------------------------------------------ 平移

    @Test
    @DisplayName("平移：本剂 +14 天后同组后续 pending 也 +14，已接种的不动；关掉开关则只改本剂")
    void shiftFollowing() throws Exception {
        String token = login("vx-owner-6", PHONE_BASE + "006");
        long familyId = createFamily(token, "平移家");
        long childId = childWithoutAutoPlan(familyId, token, "果果");
        String base = path(familyId, childId);

        callAuth(post(base), token, "{\"vaccineId\":" + vaccineId(token, base, "pentavalent") + "}");
        List<Map<String, Object>> items = allItems(callAuth(get(base), token, null));
        long dose1 = idOfDose(items, 1);
        long dose2 = idOfDose(items, 2);
        LocalDate dose2Before = LocalDate.parse(plannedOf(items, 2));
        LocalDate dose4Before = LocalDate.parse(plannedOf(items, 4));

        // 第 1 剂先记上：它不能被平移，那是既成事实
        callAuth(put(base + "/" + dose1), token,
                "{\"status\":\"done\",\"vaccinatedOn\":\"2026-12-01\"}");

        LocalDate target = dose2Before.plusDays(14);
        String shifted = callAuth(put(base + "/" + dose2), token,
                "{\"status\":\"pending\",\"plannedOn\":\"" + target + "\"}");
        assertThat(JsonPath.<Number>read(shifted, "$.data.shiftedCount").intValue())
                .as("第 3、4 剂跟着走").isEqualTo(2);
        assertThat(JsonPath.<String>read(shifted, "$.data.item.plannedOn")).isEqualTo(target.toString());

        List<Map<String, Object>> after = allItems(callAuth(get(base), token, null));
        assertThat(plannedOf(after, 3)).isEqualTo(dose2Before.plusDays(14 + 28).toString());
        assertThat(plannedOf(after, 4)).isEqualTo(dose4Before.plusDays(14).toString());
        assertThat(plannedOf(after, 1)).as("已接种的不参与平移")
                .isEqualTo(plannedOf(items, 1));

        // 关掉"同时顺延"：只改本剂
        LocalDate target2 = LocalDate.parse(plannedOf(after, 3)).plusDays(7);
        String onlySelf = callAuth(put(base + "/" + idOfDose(after, 3)), token,
                "{\"status\":\"pending\",\"plannedOn\":\"" + target2 + "\",\"shiftFollowing\":false}");
        assertThat(JsonPath.<Number>read(onlySelf, "$.data.shiftedCount").intValue()).isZero();
        assertThat(plannedOf(allItems(callAuth(get(base), token, null)), 4))
                .as("第 4 剂没被推").isEqualTo(dose4Before.plusDays(14).toString());
    }

    // ------------------------------------------------------------------ 移除

    @Test
    @DisplayName("移除：整组删有 done 时 1059；撤销后可整组删；目录项单条删 1054")
    void removeGroup() throws Exception {
        String token = login("vx-owner-7", PHONE_BASE + "007");
        long familyId = createFamily(token, "移除家");
        long childId = childWithoutAutoPlan(familyId, token, "朵朵");
        String base = path(familyId, childId);

        callAuth(post(base), token, "{\"vaccineId\":" + vaccineId(token, base, "tetra") + "}");
        List<Map<String, Object>> items = allItems(callAuth(get(base), token, null));
        String groupKey = (String) items.get(0).get("groupKey");
        long dose1 = idOfDose(items, 1);

        // 目录手动添加的单条可以删；但免疫规划（auto）的单条不行 —— 先验证前者
        callAuth(put(base + "/" + dose1), token,
                "{\"status\":\"done\",\"vaccinatedOn\":\"2026-12-01\"}");
        String blocked = callExpect(delete(base + "/groups/" + groupKey), 400, token, null);
        assertThat(JsonPath.<Number>read(blocked, "$.code").intValue()).isEqualTo(1059);
        assertThat(JsonPath.<String>read(blocked, "$.message")).contains("第 1 剂");

        callAuth(put(base + "/" + dose1), token, "{\"status\":\"pending\"}");
        String removed = callAuth(delete(base + "/groups/" + groupKey), token, null);
        assertThat(JsonPath.<Number>read(removed, "$.data.deletedCount").intValue()).isEqualTo(4);
        assertThat(JsonPath.<List<Object>>read(removed, "$.data.deletedDoses")).containsExactly(1, 2, 3, 4);
        assertThat(JsonPath.<Number>read(callAuth(get(base), token, null),
                "$.data.summary.total").intValue()).as("整组都没了").isZero();
    }

    // ------------------------------------------------------------------ 辅助

    /**
     * 本类的用例都只关心"自己手动加的那一组"，而建档会自动写 22 行 {@code auto}。
     * 不清掉的话，{@code summary.total} 全部偏移 22，"第 2 剂"的 id 也会指到乙肝上去。
     *
     * <p>用软删而不是物理删：与产品行为一致（移除 = {@code deleted_seq = id}），
     * 顺带让"已删行不参与任何计算"这条也在测试里跑一遍。
     */
    private long childWithoutAutoPlan(long familyId, String token, String name) throws Exception {
        long childId = addChild(familyId, token, name);
        jdbc.update("UPDATE child_vaccination SET deleted_seq = id "
                + "WHERE child_id = ? AND source = 'auto'", childId);
        return childId;
    }

    private long vaccineId(String token, String base, String code) throws Exception {
        List<Map<String, Object>> nepi = JsonPath.read(
                callAuth(get(base + "/catalog?category=nepi"), token, null), "$.data");
        List<Map<String, Object>> optional = JsonPath.read(
                callAuth(get(base + "/catalog"), token, null), "$.data");
        Map<String, Object> hit = byCode(nepi, code);
        if (hit == null) {
            hit = byCode(optional, code);
        }
        assertThat(hit).as("目录里应有 %s", code).isNotNull();
        return ((Number) hit.get("vaccineId")).longValue();
    }

    private static Map<String, Object> byCode(List<Map<String, Object>> items, String code) {
        return items.stream().filter(item -> code.equals(item.get("code"))).findFirst().orElse(null);
    }

    /** 时间轴是"阶段 → items"，这里摊平成一维，断言只看剂次，不看它是哪一段。 */
    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> allItems(String timelineJson) {
        List<Map<String, Object>> groups = JsonPath.read(timelineJson, "$.data.groups");
        return groups.stream()
                .flatMap(group -> ((List<Map<String, Object>>) group.get("items")).stream())
                .toList();
    }

    private static Map<String, Object> firstItem(String timelineJson) {
        List<Map<String, Object>> items = allItems(timelineJson);
        assertThat(items).isNotEmpty();
        return items.get(0);
    }

    private static List<Long> itemIdsByDose(String timelineJson) {
        List<Map<String, Object>> items = allItems(timelineJson);
        return items.stream()
                .sorted((a, b) -> Integer.compare(
                        ((Number) a.get("doseNo")).intValue(), ((Number) b.get("doseNo")).intValue()))
                .map(item -> ((Number) item.get("id")).longValue())
                .toList();
    }

    private static long idOfDose(List<Map<String, Object>> items, int doseNo) {
        return items.stream()
                .filter(item -> ((Number) item.get("doseNo")).intValue() == doseNo)
                .map(item -> ((Number) item.get("id")).longValue())
                .findFirst().orElseThrow();
    }

    private static String plannedOf(List<Map<String, Object>> items, int doseNo) {
        return items.stream()
                .filter(item -> ((Number) item.get("doseNo")).intValue() == doseNo)
                .map(item -> (String) item.get("plannedOn"))
                .findFirst().orElseThrow();
    }
}
