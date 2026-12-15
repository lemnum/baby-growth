package io.github.lemnum.growth.infrastructure.persistence.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

/**
 * {@code growth_record} 生长记录：一个宝宝一天一条身高/体重/头围。
 *
 * <p>三个测量列是<b>整数放大</b>（毫米 / 克），不是 REAL：这一列会被家长拿去和儿保手册
 * 逐位对照，浮点存储的 {@code 66.49999999999999} 会被当成"记错了"。
 * 放大与还原只发生在用例层的边界上（见 {@code GrowthService}），不在实体里做，
 * 因为实体不认识"厘米"这个单位。
 *
 * <p>{@code measuredOn} 是 {@code 'YYYY-MM-DD'} 字符串，与 {@code child.birthday} 同构：
 * 年龄靠两个日期相减算出来，若这里存毫秒，任何按 UTC 格式化都会把日期挪一天。
 */
@TableName("growth_record")
public class GrowthRecord {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long familyId;
    private Long childId;
    private String measuredOn;
    private Integer heightMm;
    private Integer weightG;
    private Integer headMm;
    private Long recordedBy;
    private Long createdAt;
    private Long updatedAt;

    /** 自增主键：插入后由 MyBatis-Plus 回填。 */
    public Long getId() {
        return id;
    }

    protected GrowthRecord() {
        // MP 需要
    }

    private GrowthRecord(Draft draft) {
        this.familyId = draft.familyId();
        this.childId = draft.childId();
        this.measuredOn = draft.measuredOn();
        this.heightMm = draft.heightMm();
        this.weightG = draft.weightG();
        this.headMm = draft.headMm();
        this.recordedBy = draft.recordedBy();
        this.createdAt = draft.now();
    }

    public static GrowthRecord of(Draft draft) {
        return new GrowthRecord(draft);
    }

    /**
     * 新增入参。三个测量值已经是放大后的整数，{@code null} 表示这次没量那一项
     * （<b>不是 0</b>：0 厘米会一路算出"生长停滞"）。
     */
    public record Draft(long familyId, long childId, String measuredOn,
                        Integer heightMm, Integer weightG, Integer headMm,
                        long recordedBy, long now) {
    }
}
