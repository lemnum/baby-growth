package io.github.lemnum.growth.infrastructure.persistence.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import io.github.lemnum.growth.application.model.Views.DiaryChildRef;
import io.github.lemnum.growth.infrastructure.persistence.entity.DiaryChild;
import java.util.List;
import org.apache.ibatis.annotations.Param;

/** {@code diary_child} Mapper：日记与宝宝的多对多关联（V26）。 */
public interface DiaryChildMapper extends BaseMapper<DiaryChild> {

    /** 某条日记当前关联的全部宝宝：主归属排第一，其余按家庭宝宝顺序。 */
    List<DiaryChildRef> listChildren(@Param("diaryId") long diaryId);

    /** 某条日记当前有效关联的 child_id 集合（编辑替换关联时做差集）。 */
    List<Long> findActiveChildIds(@Param("diaryId") long diaryId);

    /** 把 {@code primaryChildId} 对应的有效关联置为 1，其余置 0。 */
    int markPrimary(@Param("diaryId") long diaryId, @Param("primaryChildId") long primaryChildId);

    /** 解除不在此次保留集合里的关联（{@code deleted_seq = id}）。*/
    int softDeleteNotIn(@Param("diaryId") long diaryId,
                        @Param("childIds") List<Long> childIds);

    /** 解除某宝宝的全部关联（宝宝到期清理时调用），日记本身不删。 */
    int softDeleteByChild(@Param("familyId") long familyId, @Param("childId") long childId);

    /** 该宝宝关联到的全部日记 id（含回收站里的日记，清理时统一改派主归属）。 */
    List<Long> findDiaryIdsLinkedToChild(@Param("familyId") long familyId,
                                         @Param("childId") long childId);

    /**
     * 宝宝清理时给某条日记挑新的主归属：剩余关联里未删除、非待删除、家庭排序最靠前的宝宝。
     * 没有可用候选（如回收站里的日记只剩这一个关联）返回 null。
     */
    Long findReplacementChild(@Param("diaryId") long diaryId,
                              @Param("excludeChildId") long excludeChildId);
}
