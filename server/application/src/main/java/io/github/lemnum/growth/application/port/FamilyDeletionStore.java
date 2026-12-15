package io.github.lemnum.growth.application.port;

import io.github.lemnum.growth.application.model.Views.FamilyLifecycle;
import java.util.List;
import java.util.Optional;

/**
 * 家庭三段式删除的出站端口（02 §1 · S11、07 §7.2）。
 *
 * <p>为什么单独一个端口，而不再往 {@link FamilyStore} 里塞：删除要横跨
 * family / family_member / diary / diary_like / diary_comment / file_asset / child /
 * binding / relation / invite / growth_record / child_vaccination 十二张表，塞进
 * {@code FamilyStore} 会让"家庭与成员"这个内聚的端口变成一堆批量 UPDATE 的杂物袋。分开之后边界很清楚：
 * <b>FamilyStore 管家庭活着时的事，这个端口管家庭怎么消失。</b>
 *
 * <p>三个状态迁移全部是 CAS，判影响行数：
 * <ul>
 *   <li>{@link #freeze}：{@code active → frozen}，两个端同时点"申请删除"只有一次成功</li>
 *   <li>{@link #unfreeze}：{@code frozen → active}，撤销与二次确认互斥</li>
 *   <li>{@link #claimForPurge}：{@code frozen → purging} <b>且必须已到期</b>——
 *       这是"7 天不到不许删"的唯一实现点，不能只在 UI 上禁用按钮</li>
 * </ul>
 *
 * <p>后台遍历的每一步都是「把 {@code deleted_seq=0} 的改成 {@code id}」，天然幂等：
 * 进程中途挂掉，重启后扫 {@code status='purging' AND deleted_seq=0} 接着跑，不重不漏。
 */
public interface FamilyDeletionStore {

    /** 家庭状态快照。已逻辑删除的家庭返回空。 */
    Optional<FamilyLifecycle> findLifecycle(long familyId);

    /**
     * 申请删除：{@code active → frozen}。
     *
     * @param purgeAvailableAt 冷静期到期时刻，<b>申请时快照写入</b>。不在查询时用
     *                         {@code freeze_at + 当前配置} 现算：管理员把 7 天改成 3 天，
     *                         会让一批已冻结的家庭瞬间满足删除条件
     * @return false 表示家庭已不在 active（被别处冻结/删除）
     */
    boolean freeze(long familyId, long freezeAt, long purgeAvailableAt, long by);

    /**
     * 撤销：{@code frozen → active}，清空 {@code freeze_at} / {@code purge_available_at}。
     *
     * <p>只要还没二次确认，任何时候都能撤销（满了 7 天也能）——数据保护优先于流程严格。
     *
     * @return false 表示已不是 frozen（可能刚被确认删除）
     */
    boolean unfreeze(long familyId, long now);

    /**
     * 二次确认第一步：{@code frozen → purging}，<b>状态与到期放进同一条 WHERE</b>。
     *
     * <p>分开写会出现"检查时刚到期、写入时被撤销"的窗口。影响 0 行时调用方须再查一次
     * 状态来区分「不是 frozen」（409 状态已变更）与「未到期」（403 + 剩余秒数）。
     */
    boolean claimForPurge(long familyId, long now);

    /**
     * 二次确认第二步：全部 active 成员 {@code → removed / exit_reason='family_purged'}。
     *
     * <p>含创建者自己。这一刻起所有人都落到 {@code requireMember} 的 404，
     * 即"所有人都看不到"的确切时刻。<b>先移成员、再删数据</b>：反过来的话遍历期间
     * 成员还能进家庭，看到的是一条条消失的记录，比直接看不到更吓人。
     *
     * @return 被移出的成员数
     */
    int ejectMembers(long familyId, long now);

    /** 成员清空后把 {@code member_count} 归零（只对 purging 家庭生效）。 */
    void zeroMembers(long familyId, long now);

    /** 撤销该家庭全部 pending 邀请：冻结期间不该还能有人接受邀请进来。 */
    int revokePendingInvites(long familyId);

    /**
     * 空家庭判定：无日记、无宝宝档案、无其他 active 成员。
     *
     * <p>用来跳过冷静期——建错了的空家庭没有数据可保护，等 7 天纯粹是折磨。
     * 「其他成员」不含创建者自己：只有 owner + kid 的家庭<b>不是</b>空家庭（有档案、有记录）。
     */
    boolean isEmptyFamily(long familyId);

    /** 待清理的家庭（{@code status='purging' AND deleted_seq=0}），最老的先返回。 */
    List<Long> findPendingPurge(int limit);

    // ------------------------------------------------------------ 后台遍历（分批）

    /**
     * 一批日记置 {@code deleted_seq = id}，返回本批条数（0 表示这一类已清完）。
     *
     * <p>不用 {@code 1}：{@code ux_diary_...} 这类索引里 {@code deleted_seq} 参与唯一性，
     * 置成自增 id 才能让"同一行被删两次"不撞键（与日记回收站同一套约定）。
     */
    int purgeDiaries(long familyId, int limit, long now, long operatorId);

    /** 一批点赞（有 {@code family_id}，不必 join 日记）。 */
    int purgeLikes(long familyId, int limit, long now);

    /** 一批评论。 */
    int purgeComments(long familyId, int limit, long now);

    /**
     * 一批图片资产移进回收站：{@code normal → recycled}，{@code purge_at = 家庭删除时刻 + 文件保留期}。
     *
     * <p>不直接物理删盘：删家庭是逻辑删除，图片还要留 30 天给客服兜底（用户"手滑删了家庭"
     * 之后真的会来问）。物理删盘仍然由回收站清理任务统一做。
     */
    int recycleAssets(long familyId, int limit, long purgeAt, long now);

    /**
     * 一批生长记录。
     *
     * <p>不并进 {@link #purgeSmallTables}：一个孩子一生几十上百条，三四个孩子就过千，
     * "小表一轮全清"的前提不成立。与日记同样按 {@code limit} 分批。
     */
    int purgeGrowthRecords(long familyId, int limit, long now, long operatorId);

    /**
     * 小表一次性置位：child / child_account_binding / family_member_child_relation /
     * family_invite / child_vaccination。
     *
     * <p>这些表一个家庭最多几十行，分批反而多几次事务。
     * {@code family_permission_switch} 不在这里——它没有 {@code deleted_seq} 列，
     * 设计上就不参与逻辑删除（家庭都不可见了，开关留着无害），删它属于物理删除，不做。
     *
     * @return 本轮置位的总行数
     */
    int purgeSmallTables(long familyId, long now, long operatorId);

    /** 还有没有残留（日记/点赞/评论/图片/生长记录各数一次，任一非 0 即 true）。 */
    boolean hasLeftover(long familyId);

    /**
     * 收尾：{@code family.deleted_seq = id}。
     *
     * <p>CAS 在 {@code status='purging' AND deleted_seq=0} 上，返回值只用于日志——
     * 这一条失败说明另一个实例在同时收尾，结果是一样的。
     */
    boolean finish(long familyId, long by, long now);
}
