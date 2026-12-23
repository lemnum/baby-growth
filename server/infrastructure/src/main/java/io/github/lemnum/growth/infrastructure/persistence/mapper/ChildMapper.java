package io.github.lemnum.growth.infrastructure.persistence.mapper;

import io.github.lemnum.growth.application.model.Views.ChildBrief;
import io.github.lemnum.growth.application.model.Views.ChildView;
import io.github.lemnum.growth.application.port.FamilyStore;
import io.github.lemnum.growth.infrastructure.persistence.entity.Child;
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
                    @Param("backgroundFileId") Long backgroundFileId,
                    @Param("avatarFocusX") double avatarFocusX, @Param("avatarFocusY") double avatarFocusY,
                    @Param("avatarZoom") double avatarZoom,
                    @Param("backgroundFocusX") double backgroundFocusX, @Param("backgroundFocusY") double backgroundFocusY,
                    @Param("backgroundZoom") double backgroundZoom,
                    @Param("now") long now);

    /** 整包重排中的单条 CAS：{@code deleted_seq = 0} 上写 sort_order。 */
    int updateSortOrder(@Param("familyId") long familyId, @Param("childId") long childId,
                        @Param("sortOrder") int sortOrder, @Param("now") long now);

    /** 本家庭活跃宝宝的 id，重排前核对集合用。 */
    List<Long> findActiveIds(@Param("familyId") long familyId);

    /** 进入待删除：{@code deleted_seq = 0 && pending_delete_at IS NULL} 上的 CAS。 */
    int markPendingDelete(@Param("familyId") long familyId, @Param("childId") long childId,
                          @Param("requestedBy") long requestedBy, @Param("now") long now,
                          @Param("purgeAt") long purgeAt);

    /** 撤销待删除：CAS 在 {@code pending_delete_at IS NOT NULL} 上。 */
    int clearPendingDelete(@Param("familyId") long familyId, @Param("childId") long childId,
                           @Param("now") long now);

    /** 待删除宝宝的到期时间（秒级毫秒戳）；不是待删除时返回 null。 */
    Long findPendingPurgeAt(@Param("childId") long childId);

    /** 家庭里待删除宝宝的数量。重排前用它挡一下，不必把 id 列表取回来。 */
    int countPending(@Param("familyId") long familyId);

    /** 到期可清理的宝宝（一次带上 family_id，省掉逐条反查）。 */
    List<FamilyStore.ChildPurgeCandidate> findDueForPurge(
            @Param("now") long now, @Param("limit") int limit);

    /**
     * 到期清理：CAS 在 {@code pending_delete_at IS NOT NULL AND purge_at <= now} 上。
     * 级联的两条在调用方事务里，见 {@code FamilyStore#purgePendingChild} 的注释。
     */
    int purgePending(@Param("familyId") long familyId, @Param("childId") long childId,
                     @Param("deletedBy") long deletedBy, @Param("now") long now);

    /** 该宝宝首页可见的活跃日记数（按 diary_child 关联计数）；详情页展示用。 */
    int countActiveDiaries(@Param("childId") long childId);

    /**
     * 删除前置校验用：该宝宝关联的活跃日记里，**没有其他可用关联宝宝**（未删除且不在待删除）的条数。
     *
     * <p>只有这些日记会因删除而失去全部归属，因此才阻止删宝宝；
     * 还有其他宝宝的共享日记不阻止——到期清理时自动改派主归属。
     */
    int countSoleActiveDiaries(@Param("childId") long childId);
}
