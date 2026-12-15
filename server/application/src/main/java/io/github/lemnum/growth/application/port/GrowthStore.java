package io.github.lemnum.growth.application.port;

import io.github.lemnum.growth.application.model.Views.GrowthRow;
import java.util.List;
import java.util.Optional;

/**
 * 生长记录的持久化端口。
 *
 * <p>方法签名里带着 {@code familyId} 是刻意的冗余：宝宝档案已经反查过归属，理论上不带也对，
 * 但磁盘上多一个条件只花一次索引比较，而少一个条件就意味着"哪天有人把 childId 的校验挪走了"
 * 会静默变成跨家庭读写。
 *
 * <p>三个测量值在这一层<b>已经是整数</b>（毫米 / 克）。端口不认识厘米，
 * 也不做范围校验——那是用例层的事，两处都判会让"到底是谁拒绝了这次写"变得说不清。
 */
public interface GrowthStore {

    /** 新增一条，返回新记录 id。同一天已有未删记录时由唯一索引拒绝（由调用方翻译成 409）。 */
    long create(long familyId, long childId, String measuredOn,
                Integer heightMm, Integer weightG, Integer headMm, long recordedBy, long now);

    /** 按 id 取一条未删的记录。不属于该家庭 / 已删 → empty。 */
    Optional<GrowthRow> find(long familyId, long childId, long recordId);

    /** 列表：按 {@code measured_on DESC, id DESC}，OFFSET 分页（个人记录量级，不值得上游标）。 */
    List<GrowthRow> page(long childId, int offset, int limit);

    /** 未删总数，配合 {@link #page} 给前端 {@code hasMore}。 */
    long count(long childId);

    /** 曲线用：这个宝宝全部未删记录，按 {@code measured_on ASC}。 */
    List<GrowthRow> listAsc(long childId);

    /**
     * 整包替换某一条。
     *
     * <p>CAS 在 {@code deleted_seq = 0} 上：读详情到写下去的这段时间里如果别人删了它，
     * 返回 false 而不是静默成功——静默成功会让前端继续显示一条已经不在库里的记录。
     */
    boolean update(long familyId, long childId, long recordId, String measuredOn,
                   Integer heightMm, Integer weightG, Integer headMm, long now);

    /**
     * 软删：{@code deleted_seq = id}，好让同一天能重新录一次
     * （唯一索引把 {@code deleted_seq} 放进键里，死行不会占住那一天）。
     *
     * <p>记下 {@code deletedBy}：生长记录没有回收站，"谁删的"是事后唯一能查的东西。
     */
    boolean softDelete(long familyId, long childId, long recordId, long deletedBy, long now);

    /**
     * 这一天是否已有未删记录。
     *
     * <p>{@code excludeRecordId} 用于编辑：改日期时要排除自己，否则"只改身高不改日期"
     * 会被自己挡住。它只是<b>快速失败</b>用的，真正的保证仍是唯一索引——
     * 两个端同时提交同一天时，两边都会查到"没有"。
     */
    boolean existsOnDate(long childId, String measuredOn, Long excludeRecordId);
}
