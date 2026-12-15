package io.github.lemnum.growth.infrastructure.persistence.mapper;

import io.github.lemnum.growth.application.model.Views.LikeItem;
import io.github.lemnum.growth.infrastructure.persistence.entity.DiaryLike;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import java.util.List;
import org.apache.ibatis.annotations.Param;

/** {@code diary_like} Mapper。 */
public interface DiaryLikeMapper extends BaseMapper<DiaryLike> {

    /**
     * 点赞：{@code INSERT OR IGNORE}，撞 {@code ux_like(diary_id, user_id, deleted_seq)} 时静默跳过。
     *
     * <p>用 {@code OR IGNORE} 而不是 {@code ON CONFLICT(diary_id,user_id,deleted_seq) DO NOTHING}：
     * 后者要求 SQLite 3.24+，且冲突目标写错一次就变成"什么都拦不住"；{@code OR IGNORE}
     * 是 SQLite 原生的老语法，行为就是"撞任何约束都跳过本次插入"。
     * 这里三列全非空，唯一可能撞的就是那条业务唯一键，风险可控。
     *
     * @return 1 表示首次点赞；0 表示已经赞过（幂等，调用方不要改计数）
     */
    int insertIgnore(DiaryLike like);

    /**
     * 取消点赞：{@code deleted_seq = id}。
     *
     * <p>写 {@code id} 而不是 1：唯一键含 {@code deleted_seq}，"点—取—点—取"的第二轮取消
     * 要更新的是 {@code deleted_seq=0} 那行新记录，写固定值 1 会在第二轮与历史行撞键。
     *
     * @return 1 表示确实取消了一条；0 表示本来就没赞（幂等）
     */
    int cancel(@Param("diaryId") long diaryId, @Param("userId") long userId, @Param("now") long now);

    /** 当前用户是否赞过（{@code deleted_seq=0} 的那行存在即为赞）。 */
    int countActive(@Param("diaryId") long diaryId, @Param("userId") long userId);

    /**
     * 点赞人列表，按 {@code created_at ASC}。
     *
     * <p>LEFT JOIN {@code family_member} 与 {@code sys_user}，<b>不过滤成员状态</b>：
     * 已退出家庭的点赞要保留并显示原昵称（03 §3）。内连接会让"12 个赞"在有人退出后
     * 悄悄变成"9 个赞"，而用户看到的是同一批红心。
     *
     * @param viewerUserId 用来在 SQL 里直接算出 {@code mine}，免得用例层再遍历一遍比对
     */
    List<LikeItem> listLikes(@Param("diaryId") long diaryId, @Param("viewerUserId") long viewerUserId);
}
