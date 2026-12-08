package com.babygrowth.infrastructure.persistence.mapper;

import com.babygrowth.application.model.Views.ChildBrief;
import com.babygrowth.application.model.Views.ChildView;
import com.babygrowth.infrastructure.persistence.entity.Child;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import java.util.List;
import org.apache.ibatis.annotations.Param;

/** {@code child} Mapper。 */
public interface ChildMapper extends BaseMapper<Child> {

    ChildView findChild(@Param("id") long id);

    int countByFamily(@Param("familyId") long familyId);

    /**
     * 一次取回多个家庭的宝宝（「我的家庭」列表用）。
     *
     * <p>{@code familyIds} 不能为空集合：MyBatis 会展开成 {@code IN ()}，SQLite 直接语法错误。
     * 空集合由调用方短路返回，不进这里。
     */
    List<ChildBrief> findBriefsByFamilies(@Param("familyIds") List<Long> familyIds);

    /** 单条 brief（性别 + 排序）。档案页要用，时间轴/相册那条热路径不用它。 */
    ChildBrief findBrief(@Param("childId") long childId);

    /**
     * 改名 + 性别 + 生日，整包替换。
     *
     * <p>CAS 在 {@code deleted_seq = 0 AND family_id} 上：既防并发编辑覆盖一条刚被删的档案，
     * 也顺手做了归属校验（不信任调用方传的 familyId 与 childId 是同一家）。
     *
     * @return 0 表示档案不存在或已删
     */
    int updateChild(@Param("familyId") long familyId, @Param("childId") long childId,
                    @Param("name") String name, @Param("gender") String gender,
                    @Param("birthday") String birthday, @Param("avatarFileId") Long avatarFileId,
                    @Param("backgroundFileId") Long backgroundFileId, @Param("now") long now);

    /** 整包重排中的单条 CAS：{@code deleted_seq = 0} 上写 sort_order。 */
    int updateSortOrder(@Param("familyId") long familyId, @Param("childId") long childId,
                        @Param("sortOrder") int sortOrder, @Param("now") long now);

    /** 本家庭活跃宝宝的 id，重排前核对集合用。 */
    List<Long> findActiveIds(@Param("familyId") long familyId);

    /**
     * 逻辑删除。{@code deleted_seq = id} 而不是 1：唯一索引如果将来带上这一列，
     * 写固定值会让"删—建—删"第二轮撞上第一轮的历史行（与点赞取消同一个理由）。
     *
     * <p>级联的两条在调用方的事务里，见 {@code FamilyStore#softDeleteChild} 的注释。
     */
    int softDelete(@Param("familyId") long familyId, @Param("childId") long childId,
                   @Param("deletedBy") long deletedBy, @Param("now") long now);

    /** 该宝宝名下活跃日记数。删除档案的前置校验，走 {@code ix_diary_child} 前缀。 */
    int countActiveDiaries(@Param("childId") long childId);
}
