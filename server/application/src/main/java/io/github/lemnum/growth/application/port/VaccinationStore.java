package io.github.lemnum.growth.application.port;

import io.github.lemnum.growth.application.model.Views.DiseaseRow;
import io.github.lemnum.growth.application.model.Views.VaccinationRow;
import io.github.lemnum.growth.application.model.Views.VaccineDoseRow;
import io.github.lemnum.growth.application.model.Views.VaccineRow;
import io.github.lemnum.growth.application.model.Views.VaccineSchemeRow;
import java.util.List;
import java.util.Optional;

/**
 * 疫苗接种的持久化端口：右边是三层只读目录，左边是宝宝的接种表。
 *
 * <p>三条定得比较硬的约定：
 *
 * <p><b>1. 目录只读，且不按 status 过滤。</b>{@code status='hidden'} 的品种也要读得到，
 * 否则"这个品种下架了，但宝宝的计划里还有它的行"会变成一串没有名字的空白卡片
 * （JOIN 不到名字）。过滤放在用例层：能加不能加是业务判断，不是存储判断。
 *
 * <p><b>2. 接种表的所有写操作都带 {@code fromStatus}。</b>状态迁移是本模块唯一的并发点，
 * 两台手机同时点"已接种"时，后到的那次必须拿到 0 行并翻译成 {@code 409/5022}，
 * 而不是把前一次的结果覆盖掉。这一条只能靠 {@code WHERE status = ?} 实现，
 * 用例层"先查再写"在两个写者之间是空的。
 *
 * <p><b>3. 本端口不认识"同组"以外的分组。</b>顺序约束、日期平移、整组删除都只按
 * {@code group_key} 找同组，<b>不许拿 {@code scheme_id} 反推</b>——同一个方案可以被加两次，
 * 按方案分组会让两组互相卡死（设计稿 D6b）。分组查询只提供
 * {@link #listByGroup(long, long, String)} 一种形态，就是为了不留那条路。
 */
public interface VaccinationStore {

    // ------------------------------------------------------------------ 目录（只读）

    /** 按 id 取品种，<b>不过滤 status</b>：下架品种的历史行仍要能显示名字。 */
    Optional<VaccineRow> findVaccine(long vaccineId);

    /** 疫苗库列表。{@code category} 为 null 表示不限；{@code keyword} 匹配名称与预防疾病。 */
    List<VaccineRow> listVaccines(String category, String keyword);

    /** 某品种的全部方案，按 {@code sort_no}。 */
    List<VaccineSchemeRow> listSchemes(long vaccineId);

    /** 全部方案。疫苗库一次要拼 24 个品种的剂次总数，逐品种查就是 24 次往返。 */
    List<VaccineSchemeRow> listAllSchemes();

    /** 某方案的剂次，按 {@code dose_no} 升序——"从第 k 剂起加几剂"依赖这个顺序。 */
    List<VaccineDoseRow> listDoses(long schemeId);

    /** 全部剂次。理由同 {@link #listAllSchemes()}。 */
    List<VaccineDoseRow> listAllDoses();

    /** 某疫苗可预防的疾病（含下架病种，由用例层过滤后的顺序即展示顺序）。 */
    List<DiseaseRow> listDiseasesOfVaccine(long vaccineId);

    /** 按 id 取疾病，<b>不过滤 status</b>（下架病种按不存在处理由用例层判断）。 */
    Optional<DiseaseRow> findDisease(long diseaseId);

    /** 可预防某疾病的疫苗（含下架品种，由用例层过滤）。 */
    List<VaccineRow> listVaccinesOfDisease(long diseaseId);

    // ------------------------------------------------------------------ 宝宝接种表

    /**
     * 这个宝宝的全部未删接种行，<b>含 skipped</b>。
     *
     * <p>隐藏不接种项是<b>出参过滤</b>，不是查询条件：顺序校验要把 {@code skipped} 当成
     * "已处理"，一旦在 SQL 里滤掉它，"第 1 剂标记不接种"就会被当成"第 1 剂没处理"，
     * 第 2 剂永远打不了。所以这里一次取全量，过滤只发生在装配响应时。
     */
    List<VaccinationRow> listByChild(long childId);

    /** 取一行。不属于该家庭 / 已删 → empty。 */
    Optional<VaccinationRow> find(long familyId, long childId, long itemId);

    /**
     * 同组的全部未删行，按 {@code dose_no} 升序。
     *
     * <p>顺序约束（前序是否处理完、后面是否已有 done）、日期平移、整组删除都走它，
     * 命中 {@code ix_vacc_group}，行数 ≤ 20。
     */
    List<VaccinationRow> listByGroup(long familyId, long childId, String groupKey);

    // ------------------------------------------------------------------ 写

    /** 新增一行，返回新 id。一次添加 = 一组：同一次循环里的行共用同一个 {@code groupKey}。 */
    long create(NewItem item);

    /**
     * 置为已接种。{@code fromStatus} 只允许 {@code pending} 或 {@code skipped}
     * （"跳过"也能直接补记）。影响 0 行 = 状态已变 → 用例层翻译成 {@code 409/5022}。
     */
    boolean markDone(long familyId, long childId, long itemId, String fromStatus,
                     String vaccinatedOn, String place, String note, long userId, long now);

    /** 撤销接种：{@code done → pending}，同时清空接种日 / 地点 / 备注 / 记录人。 */
    boolean undoDone(long familyId, long childId, long itemId, long now);

    /** 标记不接种：{@code pending → skipped}。不受顺序约束。 */
    boolean markSkipped(long familyId, long childId, long itemId, String skipReason, long now);

    /** 取消不接种：{@code skipped → pending}。 */
    boolean unskip(long familyId, long childId, long itemId, long now);

    /**
     * 改计划日（本剂）。
     *
     * <p>两列一起写：{@code planned_on} 非空的行走绝对日期，为空的行走 {@code offset_days}。
     * 分两个方法更"干净"，但那样调用方就要按"哪列为空"分支，而判断依据其实是同一件事
     * ——这行的计划日是绝对日期还是跟着生日走的偏移量。
     */
    boolean updatePlan(long familyId, long childId, long itemId, String plannedOn, int offsetDays, long now);

    /**
     * 顺延：{@code offset_days += delta}，<b>不动 {@code planned_on}</b>。
     *
     * <p>与 {@link #updatePlan} 分开是因为语义不同：这里只给"跟着生日走"的行用，
     * 它保留"改生日自动跟随"的能力；绝对值行若走这里，偏移量会被写脏。
     */
    boolean shiftOffset(long familyId, long childId, long itemId, int delta, long now);

    /** 软删一行：{@code deleted_seq = id}。 */
    boolean softDelete(long familyId, long childId, long itemId, long userId, long now);

    /** 软删整组，返回影响行数。 */
    int softDeleteGroup(long familyId, long childId, String groupKey, long userId, long now);

    /**
     * 新增入参。
     *
     * <p>日期是 {@code 'YYYY-MM-DD'} 字符串，不是毫秒：与 {@code child.birthday} 同构，
     * 按毫秒存在任何 UTC 格式化下都会把日期挪一天。
     *
     * <p>{@code plannedOn} 允许为 null：自定义疫苗可以"还没定日子"，
     * 那一行不进"下次接种"、也不进逾期统计——这比补一个编造的日期诚实。
     */
    record NewItem(long familyId, long childId,
                   String source, String groupKey, String groupTitle,
                   Long vaccineId, Long schemeId, String customName,
                   int doseNo, Integer doseTotal, String plannedOn, int offsetDays,
                   long createdBy, long now) {
    }
}
