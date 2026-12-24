package io.github.lemnum.growth.infrastructure.persistence.mapper;

import io.github.lemnum.growth.application.model.Views.DiseaseRow;
import io.github.lemnum.growth.application.model.Views.VaccineDoseRow;
import io.github.lemnum.growth.application.model.Views.VaccineRow;
import io.github.lemnum.growth.application.model.Views.VaccineSchemeRow;
import java.util.List;
import org.apache.ibatis.annotations.Param;

/**
 * 疫苗目录（品种 / 方案 / 剂次）的只读 Mapper。
 *
 * <p>不带 <b>任何</b> 写方法：目录是平台数据，改动只走迁移脚本。让业务代码能改目录，
 * 第一天就会有人"顺手把某个品种 auto_add 打开"，然后所有新宝宝的计划都悄悄变了。
 *
 * <p><b>不过滤 {@code status}</b>：下架的品种仍然要能显示名字（宝宝计划里还有它的行）。
 * "能不能添加"由用例层按 {@code status='active'} 判断——那是业务规则，不该藏在 SQL 里。
 *
 * <p>{@link #listAllSchemes()} / {@link #listAllDoses()} 是为疫苗库准备的：
 * 一次返回 24 个品种的方案与 70 条剂次，在内存里拼装，比逐品种查 24 次省 47 次往返。
 * 目录总量是"几十行"级别，不可能撑爆内存。
 */
public interface VaccineCatalogMapper {

    /** 按 id 取品种（含下架品种，见类注释）。 */
    VaccineRow findVaccine(@Param("vaccineId") long vaccineId);

    /**
     * 疫苗库列表。
     *
     * @param category {@code nepi} / {@code optional}；为 null 表示不限
     * @param keyword  匹配名称与预防疾病；为 null 表示不筛
     */
    List<VaccineRow> listVaccines(@Param("category") String category,
                                  @Param("keyword") String keyword);

    /** 某品种的全部方案，按 {@code sort_no}。 */
    List<VaccineSchemeRow> listSchemes(@Param("vaccineId") long vaccineId);

    /** 全部方案，按 {@code vaccine_id, sort_no}。 */
    List<VaccineSchemeRow> listAllSchemes();

    /** 某方案的剂次，按 {@code dose_no} 升序——"从第 k 剂起加几剂"依赖这个顺序。 */
    List<VaccineDoseRow> listDoses(@Param("schemeId") long schemeId);

    /** 全部剂次，按 {@code scheme_id, dose_no}。 */
    List<VaccineDoseRow> listAllDoses();

    // ------------------------------------------------------------------ 疾病目录（V27，只读）

    /** 某疫苗可预防的疾病，按 {@code vaccine_disease.sort_no} 升序（含下架病种，由用例层过滤）。 */
    List<DiseaseRow> listDiseasesOfVaccine(@Param("vaccineId") long vaccineId);

    /** 按 id 取疾病（含下架病种，由用例层判断是否视为不存在）。 */
    DiseaseRow findDisease(@Param("diseaseId") long diseaseId);

    /** 可预防某疾病的全部疫苗，按 {@code vaccine.sort_no} 升序（含下架品种，由用例层过滤）。 */
    List<VaccineRow> listVaccinesOfDisease(@Param("diseaseId") long diseaseId);
}
