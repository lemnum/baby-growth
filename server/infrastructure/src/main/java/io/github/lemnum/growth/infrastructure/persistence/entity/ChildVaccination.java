package io.github.lemnum.growth.infrastructure.persistence.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

/**
 * {@code child_vaccination} 宝宝接种表：<b>计划与接种结果同行</b>。
 *
 * <p>为什么不分两张表（计划一张、接种记录一张）：一剂最多接种一次，拆开是严格 1:1，
 * 换来的只有多一次 JOIN 和一处"两边不一致"的可能。而"计划改了、记录还在"这种状态
 * 一旦存在，任何统计都要先定义"以哪边为准"。
 *
 * <p>{@code vaccineId} / {@code schemeId} 允许为 {@code null}：自定义疫苗不挂目录，
 * 靠 {@code customName + doseNo} 自描述。<b>不拿 0 当哨兵</b>——0 会被误当成真实 id，
 * 而 id=0 在 JOIN 里静默匹配不到，故障表现是"名字凭空消失"。
 *
 * <p>{@code groupKey} 是"一次添加 = 一组"的标识，顺序约束、日期平移、整组删除都只认它。
 * 本表<b>没有任何唯一索引</b>，重复添加由"一次确认"处理（设计稿 D6）。
 *
 * <p>日期都是 {@code 'YYYY-MM-DD'} 字符串，不是毫秒：与 {@code child.birthday} 同构，
 * 按毫秒存在任何 UTC 格式化下都会把日期挪一天。
 */
@TableName("child_vaccination")
public class ChildVaccination {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long familyId;
    private Long childId;
    private String source;
    private String groupKey;
    private String groupTitle;
    private Long vaccineId;
    private Long schemeId;
    private String customName;
    private Integer doseNo;
    private Integer doseTotal;
    private String status;
    private String plannedOn;
    private Integer offsetDays;
    private String vaccinatedOn;
    private String place;
    private String note;
    private String skipReason;
    private Long recordedBy;
    private Long createdBy;
    private Long createdAt;
    private Long updatedAt;
    private Long deletedSeq;
    private Long deletedAt;
    private Long deletedBy;

    /** 自增主键：插入后由 MyBatis-Plus 回填。 */
    public Long getId() {
        return id;
    }

    protected ChildVaccination() {
        // MP 需要
    }

    private ChildVaccination(Draft draft) {
        this.familyId = draft.familyId();
        this.childId = draft.childId();
        this.source = draft.source();
        this.groupKey = draft.groupKey();
        this.groupTitle = draft.groupTitle();
        this.vaccineId = draft.vaccineId();
        this.schemeId = draft.schemeId();
        this.customName = draft.customName();
        this.doseNo = draft.doseNo();
        this.doseTotal = draft.doseTotal();
        // 新建一律 pending。不提供"直接建一条 done"的入口：那会绕开顺序约束
        this.status = "pending";
        this.plannedOn = draft.plannedOn();
        this.offsetDays = draft.offsetDays();
        this.createdBy = draft.createdBy();
        this.createdAt = draft.now();
    }

    public static ChildVaccination of(Draft draft) {
        return new ChildVaccination(draft);
    }

    /**
     * 新增入参。
     *
     * <p>{@code plannedOn} 可以是 {@code null}（自定义疫苗"还没定日子"）；
     * {@code offsetDays} 只有"跟着生日走"的行才有意义，手动添加与自定义项一律 0。
     */
    public record Draft(long familyId, long childId, String source,
                        String groupKey, String groupTitle,
                        Long vaccineId, Long schemeId, String customName,
                        int doseNo, Integer doseTotal,
                        String plannedOn, int offsetDays,
                        long createdBy, long now) {
    }
}
