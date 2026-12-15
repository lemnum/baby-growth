package io.github.lemnum.growth.infrastructure.persistence.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

/**
 * {@code family} 家庭。三态删除：{@code active → frozen → purging}（02 §1 · S11）。
 *
 * <p>{@code purge_available_at} 在申请删除时**快照**，查询时不按当前配置现算——
 * 否则把冷静期从 7 天调成 3 天，所有已冻结家庭会瞬间满足删除条件。
 */
@TableName("family")
public class Family {

    public static final String STATUS_ACTIVE = "active";

    @TableId(type = IdType.AUTO)
    private Long id;

    private String name;
    private Long coverFileId;
    private Long ownerMemberId;
    private Integer memberCount;
    private Integer maxMembers;
    private String status;
    private Long createdAt;

    /** 上次改名时间。NULL = 从未改过（建家庭不算改名），新家庭当天可改一次。 */
    private Long nameChangedAt;

    /** 自增主键：插入后由 MyBatis-Plus 回填，用例层用它串后续写入。 */
    public Long getId() {
        return id;
    }

    protected Family() {
        // MP 需要
    }

    private Family(String name, long maxMembers, long now) {
        this.name = name;
        this.maxMembers = (int) maxMembers;
        this.memberCount = 1;
        this.status = STATUS_ACTIVE;
        this.createdAt = now;
    }

    /**
     * 建家庭：此时还不知道 owner_member_id（要先插成员行拿 id），
     * 由用例层在建完成员后回填，同一事务内完成。
     */
    public static Family create(String name, long maxMembers, long now) {
        return new Family(name, maxMembers, now);
    }
}
