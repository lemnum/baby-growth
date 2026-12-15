package io.github.lemnum.growth.infrastructure.persistence.mapper;

import io.github.lemnum.growth.application.model.Views.VaccinationRow;
import io.github.lemnum.growth.infrastructure.persistence.entity.ChildVaccination;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import java.util.List;
import org.apache.ibatis.annotations.Param;

/**
 * {@code child_vaccination} Mapper。
 *
 * <p>读方法全部 JOIN 出目录名称与剂次月龄（见 XML 的 {@code rowColumns}）：时间轴一次要
 * 20–80 行，逐行回查目录就是 80 次 1 行查询，而目录是只读的，JOIN 不会引入一致性问题。
 *
 * <p><b>所有写方法都带 {@code fromStatus}</b>：状态迁移是本模块唯一的并发点，
 * CAS 只能落在 {@code WHERE status = ?} 上。"先查再写"在两个写者之间是空的。
 */
public interface ChildVaccinationMapper extends BaseMapper<ChildVaccination> {

    /** 这个宝宝的全部未删行（<b>含 skipped</b>），按 {@code dose_no} 排序交给用例层再排。 */
    List<VaccinationRow> listByChild(@Param("childId") long childId);

    /** 取一行，带 {@code family_id} 冗余条件：宝宝归属已在用例层反查过，这是"便宜的第二次确认"。 */
    VaccinationRow findOne(@Param("familyId") long familyId,
                           @Param("childId") long childId,
                           @Param("itemId") long itemId);

    /** 同组全部未删行（<b>含 skipped</b>），按 {@code dose_no} 升序。 */
    List<VaccinationRow> listByGroup(@Param("familyId") long familyId,
                                     @Param("childId") long childId,
                                     @Param("groupKey") String groupKey);

    /**
     * 置为已接种。
     *
     * <p>{@code fromStatus} 传 {@code 'pending'} 是常规记录，传 {@code 'skipped'} 是"跳过的那一剂
     * 其实打了"——两条路写同一句话，但都必须带上期望的原状态，否则并发下会互相覆盖。
     * {@code skip_reason} 顺手清空：已接种的剂次还留着"不接种原因"是自相矛盾的。
     */
    int markDone(@Param("familyId") long familyId,
                 @Param("childId") long childId,
                 @Param("itemId") long itemId,
                 @Param("fromStatus") String fromStatus,
                 @Param("vaccinatedOn") String vaccinatedOn,
                 @Param("place") String place,
                 @Param("note") String note,
                 @Param("userId") long userId,
                 @Param("now") long now);

    /** 撤销接种：清空四项接种记录，计划日期不动（那是"计划"，不是"事实"）。 */
    int undoDone(@Param("familyId") long familyId,
                 @Param("childId") long childId,
                 @Param("itemId") long itemId,
                 @Param("now") long now);

    /** 标记不接种。不由这里校验顺序：跳过不是接种，任何时候都能标。 */
    int markSkipped(@Param("familyId") long familyId,
                    @Param("childId") long childId,
                    @Param("itemId") long itemId,
                    @Param("skipReason") String skipReason,
                    @Param("now") long now);

    /** 取消不接种。 */
    int unskip(@Param("familyId") long familyId,
               @Param("childId") long childId,
               @Param("itemId") long itemId,
               @Param("now") long now);

    /**
     * 改计划日（单行）。两列一起写：{@code plannedOn} 非空的行走绝对日期，
     * 为空的行走 {@code offsetDays}。调用方已经算好该写哪一列。
     */
    int updatePlan(@Param("familyId") long familyId,
                   @Param("childId") long childId,
                   @Param("itemId") long itemId,
                   @Param("plannedOn") String plannedOn,
                   @Param("offsetDays") int offsetDays,
                   @Param("now") long now);

    /** 顺延"跟着生日走"的行：只加偏移量，<b>不碰 planned_on</b>。 */
    int shiftOffset(@Param("familyId") long familyId,
                    @Param("childId") long childId,
                    @Param("itemId") long itemId,
                    @Param("delta") int delta,
                    @Param("now") long now);

    /** 软删一行：{@code deleted_seq = id}，与生长记录同一套写法。 */
    int softDelete(@Param("familyId") long familyId,
                   @Param("childId") long childId,
                   @Param("itemId") long itemId,
                   @Param("userId") long userId,
                   @Param("now") long now);

    /** 软删整组，返回影响行数。 */
    int softDeleteGroup(@Param("familyId") long familyId,
                        @Param("childId") long childId,
                        @Param("groupKey") String groupKey,
                        @Param("userId") long userId,
                        @Param("now") long now);

    /**
     * 删宝宝时的级联：把这个孩子的全部未删接种行一起置 {@code deleted_seq = id}。
     *
     * <p>不带 {@code status} 条件，也不管 done / skipped：档案都没了，
     * 留着一堆"已接种"只会变成查不到、也删不掉的孤儿行。
     *
     * <p>放在到期清理（{@code ChildPurger}）里跑，不在"申请删除"时跑——
     * 7 天冷静期内随时可以撤销，提前拆数据就没有东西可恢复了。
     */
    int softDeleteByChild(@Param("childId") long childId,
                          @Param("deletedBy") long deletedBy,
                          @Param("now") long now);
}
