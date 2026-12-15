package io.github.lemnum.growth.infrastructure.persistence.mapper;

import io.github.lemnum.growth.application.model.Views.GrowthRow;
import io.github.lemnum.growth.infrastructure.persistence.entity.GrowthRecord;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import java.util.List;
import org.apache.ibatis.annotations.Param;

/** {@code growth_record} Mapper。 */
public interface GrowthRecordMapper extends BaseMapper<GrowthRecord> {

    /**
     * 取一条未删记录。
     *
     * <p>带 {@code family_id} 条件：{@code childId} 的归属在用例层已经反查过，
     * 这里再对一次是"便宜的冗余条件"，防的是将来有人把上面那道校验改掉。
     */
    GrowthRow findOne(@Param("familyId") long familyId,
                      @Param("childId") long childId,
                      @Param("recordId") long recordId);

    /**
     * 列表：按 {@code measured_on DESC, id DESC}。
     *
     * <p>这里用 OFFSET 而不是游标：生长记录是"一个孩子一生几十条"的量级，
     * 而且只在页面里翻两下；游标分页在这里换不到任何东西，只会让前端多维护一对 cursor。
     * 索引 {@code ix_growth_child(child_id, measured_on DESC)} 直接覆盖排序。
     */
    List<GrowthRow> page(@Param("childId") long childId,
                         @Param("offset") int offset,
                         @Param("limit") int limit);

    long countByChild(@Param("childId") long childId);

    /** 曲线用：全部未删记录，按月龄（即 {@code measured_on}）升序。 */
    List<GrowthRow> listAsc(@Param("childId") long childId);

    /**
     * 整包替换，CAS 在 {@code deleted_seq = 0} 上。
     *
     * @return 影响行数；0 表示这条已经被删了（或不属于这个宝宝）
     */
    int updateRecord(@Param("familyId") long familyId,
                     @Param("childId") long childId,
                     @Param("recordId") long recordId,
                     @Param("measuredOn") String measuredOn,
                     @Param("heightMm") Integer heightMm,
                     @Param("weightG") Integer weightG,
                     @Param("headMm") Integer headMm,
                     @Param("now") long now);

    /**
     * 软删。{@code deleted_seq = id} 而不是 1：唯一索引是
     * {@code (child_id, measured_on, deleted_seq)}，用 1 的话"同一天删了再录再删"
     * 会撞上一条早就删过的行。
     */
    int softDelete(@Param("familyId") long familyId,
                   @Param("childId") long childId,
                   @Param("recordId") long recordId,
                   @Param("deletedBy") long deletedBy,
                   @Param("now") long now);

    /** 同一天是否已有未删记录；{@code excludeRecordId} 用于编辑时排除自己。 */
    int countOnDate(@Param("childId") long childId,
                    @Param("measuredOn") String measuredOn,
                    @Param("excludeRecordId") Long excludeRecordId);

    /**
     * 删宝宝时的级联：把这个孩子的全部未删生长记录一起置 {@code deleted_seq = id}。
     *
     * <p>只按 {@code child_id}：调用方从 child 表扫到期候选，归属已经确定。
     * 与 {@link #softDelete} 一样写 id 不写 1，{@code ux_growth_child_day} 才不会撞。
     */
    int softDeleteByChild(@Param("childId") long childId,
                          @Param("deletedBy") long deletedBy,
                          @Param("now") long now);
}
