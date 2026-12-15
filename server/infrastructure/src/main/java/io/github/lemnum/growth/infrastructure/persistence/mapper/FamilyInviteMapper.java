package io.github.lemnum.growth.infrastructure.persistence.mapper;

import io.github.lemnum.growth.application.model.Views.InviteView;
import io.github.lemnum.growth.infrastructure.persistence.entity.FamilyInvite;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import java.util.List;
import org.apache.ibatis.annotations.Param;

/** {@code family_invite} Mapper。 */
public interface FamilyInviteMapper extends BaseMapper<FamilyInvite> {

    /** 单条邀请。{@code now} 只用来算 {@code expired} 派生列。 */
    InviteView findInvite(@Param("id") long id, @Param("now") long now);

    /** 该家庭发出的 pending（未过期）。 */
    List<InviteView> findPendingOfFamily(@Param("familyId") long familyId, @Param("now") long now);

    /**
     * 该家庭近 {@code since} 以来发出的邀请，全状态（回执列表）。
     *
     * <p>与 {@link #findPendingOfFamily} 的差别只在 WHERE：这里不筛 status 与过期，
     * 因为"对方拒绝了"和"过期了"正是邀请方要看的回执。{@code since} 把窗口限在近 N 天，
     * 否则一个用了三年的家庭会把全部历史邀请一次拉出来。
     */
    List<InviteView> findRecentOfFamily(@Param("familyId") long familyId,
                                        @Param("since") long since,
                                        @Param("now") long now,
                                        @Param("limit") int limit);

    /**
     * 发给我的 pending（未过期）。
     *
     * <p>两种命中方式：
     * <ul>
     *   <li>{@code invitee_user_id = 我}（已注册且已匹配）</li>
     *   <li>{@code invitee_user_id IS NULL} 且我的手机号/邮箱与该邀请的标识相同（预邀请）</li>
     * </ul>
     * 第二条是 07 §4 第 2 步的"身份兜底匹配"。写在 SQL 里而不是靠注册后回填：
     * 回填失败意味着用户永远看不到邀请，而这条判断是幂等的、每次都能算对。
     */
    List<InviteView> findPendingForUser(@Param("userId") long userId, @Param("now") long now);

    int countPending(@Param("familyId") long familyId,
                     @Param("inviteeType") String inviteeType,
                     @Param("inviteeValue") String inviteeValue);

    /** CAS：pending 且未过期才能被接受。 */
    int accept(@Param("id") long id, @Param("memberId") long memberId, @Param("now") long now);

    /** CAS：pending 才能被拒绝。 */
    int reject(@Param("id") long id, @Param("now") long now);

    /** CAS：pending 才能被撤销，且必须属于这个家庭（防越权撤销别家的邀请）。 */
    int revoke(@Param("id") long id, @Param("familyId") long familyId, @Param("now") long now);
}
