package io.github.lemnum.growth.infrastructure.persistence.mapper;

import io.github.lemnum.growth.application.model.Views.FamilyLifecycle;
import java.util.List;
import org.apache.ibatis.annotations.Param;

/**
 * 家庭三段式删除的专用 Mapper。
 *
 * <p>不继承 {@code BaseMapper}：这里没有"按实体增删改查"，全是跨表的批量 UPDATE 与 CAS，
 * 继承过来只会带进一堆用不到的通用方法。
 */
public interface FamilyDeletionMapper {

    /** 家庭状态快照（已逻辑删除的返回 null）。 */
    FamilyLifecycle findLifecycle(@Param("familyId") long familyId);

    /** CAS：active → frozen。 */
    int freeze(@Param("familyId") long familyId, @Param("freezeAt") long freezeAt,
               @Param("purgeAvailableAt") long purgeAvailableAt, @Param("by") long by);

    /** CAS：frozen → active，三个字段一起清空。 */
    int unfreeze(@Param("familyId") long familyId, @Param("now") long now);

    /** CAS：frozen 且已到期 → purging。 */
    int claimForPurge(@Param("familyId") long familyId, @Param("now") long now);

    /** 全部 active 成员 → removed / family_purged。 */
    int ejectMembers(@Param("familyId") long familyId, @Param("now") long now);

    int zeroMembers(@Param("familyId") long familyId, @Param("now") long now);

    int revokePendingInvites(@Param("familyId") long familyId);

    /** 1 表示空家庭（无日记、无档案、无其他成员）。 */
    int countNonEmptySignals(@Param("familyId") long familyId);

    List<Long> findPendingPurge(@Param("limit") int limit);

    int purgeDiaries(@Param("familyId") long familyId, @Param("limit") int limit,
                     @Param("now") long now, @Param("operatorId") long operatorId);

    int purgeLikes(@Param("familyId") long familyId, @Param("limit") int limit,
                   @Param("now") long now);

    /** 日记与宝宝的多对多关联（V26）：家庭清理时一并逻辑删除。 */
    int purgeDiaryChildren(@Param("familyId") long familyId, @Param("limit") int limit);

    int purgeComments(@Param("familyId") long familyId, @Param("limit") int limit,
                      @Param("now") long now);

    int recycleAssets(@Param("familyId") long familyId, @Param("limit") int limit,
                      @Param("purgeAt") long purgeAt, @Param("now") long now);

    int purgeChildren(@Param("familyId") long familyId, @Param("limit") int limit,
                      @Param("now") long now, @Param("operatorId") long operatorId);

    int purgeBindings(@Param("familyId") long familyId, @Param("limit") int limit,
                      @Param("now") long now);

    int purgeRelations(@Param("familyId") long familyId, @Param("limit") int limit,
                       @Param("now") long now);

    int purgeInvites(@Param("familyId") long familyId, @Param("limit") int limit,
                     @Param("now") long now);

    int purgeGrowthRecords(@Param("familyId") long familyId, @Param("limit") int limit,
                           @Param("now") long now, @Param("operatorId") long operatorId);

    int purgeVaccinations(@Param("familyId") long familyId, @Param("limit") int limit,
                          @Param("now") long now, @Param("operatorId") long operatorId);

    /** 1 表示还有残留（日记/点赞/评论/图片/生长记录任一类未清完）。 */
    int countLeftover(@Param("familyId") long familyId);

    int finish(@Param("familyId") long familyId, @Param("by") long by, @Param("now") long now);
}
