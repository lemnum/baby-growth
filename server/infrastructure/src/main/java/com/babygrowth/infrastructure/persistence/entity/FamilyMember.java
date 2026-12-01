package com.babygrowth.infrastructure.persistence.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

/**
 * {@code family_member} 家庭成员。
 *
 * <p>角色建家庭时确定、不可变更（转让是 owner 整体转移，走独立用例）。
 * 部分唯一索引 {@code ux_member_owner} 保证每个家庭最多 1 个 active owner。
 */
@TableName("family_member")
public class FamilyMember {

    public static final String ROLE_OWNER = "owner";
    public static final String ROLE_PARENT = "parent";
    public static final String ROLE_KID = "kid";
    public static final String STATUS_ACTIVE = "active";

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long familyId;
    private Long userId;
    private String role;
    private String status;
    private Long joinedAt;

    /** 自增主键：插入后由 MyBatis-Plus 回填，用例层用它串后续写入。 */
    public Long getId() {
        return id;
    }

    protected FamilyMember() {
        // MP 需要
    }

    private FamilyMember(Long familyId, Long userId, String role, long now) {
        this.familyId = familyId;
        this.userId = userId;
        this.role = role;
        this.status = STATUS_ACTIVE;
        this.joinedAt = now;
    }

    public static FamilyMember owner(long familyId, long userId, long now) {
        return new FamilyMember(familyId, userId, ROLE_OWNER, now);
    }

    public static FamilyMember of(long familyId, long userId, String role, long now) {
        return new FamilyMember(familyId, userId, role, now);
    }
}
