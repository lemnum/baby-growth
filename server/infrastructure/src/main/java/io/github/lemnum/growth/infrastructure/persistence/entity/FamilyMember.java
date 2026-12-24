package io.github.lemnum.growth.infrastructure.persistence.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

/**
 * {@code family_member} 家庭成员。
 *
 * <p>{@code role} 只表达<b>权限档位</b>（parent / relative / kid），不表达创建者身份：
 * 创建者是 {@code family.owner_member_id} 指向的那一行，由
 * {@code (f.owner_member_id = m.id)} 现算。{@code role='owner'} 这个取值已经废弃——
 * 它原来和 {@code owner_member_id} 是同一事实的两份拷贝，转让时要靠两步 CAS 维持一致。
 */
@TableName("family_member")
public class FamilyMember {

    public static final String ROLE_PARENT = "parent";
    public static final String ROLE_RELATIVE = "relative";
    public static final String ROLE_KID = "kid";
    public static final String STATUS_ACTIVE = "active";

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long familyId;
    private Long userId;
    private String role;
    private String status;
    private Long joinedAt;

    /**
     * 创建者给这一行起的私称（V19），只有创建者看得到。
     *
     * <p>接受邀请时由 {@code family_invite.remark} 带过来（V28），之后可在成员页单独修改。
     * {@code null} 表示没备注，空白串在用例层已归一成 {@code null}。
     */
    private String remark;

    /** 自增主键：插入后由 MyBatis-Plus 回填，用例层用它串后续写入。 */
    public Long getId() {
        return id;
    }

    protected FamilyMember() {
        // MP 需要
    }

    private FamilyMember(Long familyId, Long userId, String role, String remark, long now) {
        this.familyId = familyId;
        this.userId = userId;
        this.role = role;
        this.remark = remark;
        this.status = STATUS_ACTIVE;
        this.joinedAt = now;
    }

    public static FamilyMember of(long familyId, long userId, String role, String remark, long now) {
        return new FamilyMember(familyId, userId, role, remark, now);
    }
}
