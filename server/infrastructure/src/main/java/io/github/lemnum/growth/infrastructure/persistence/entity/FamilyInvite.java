package io.github.lemnum.growth.infrastructure.persistence.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

/**
 * {@code family_invite} 单点邀请。
 *
 * <p>状态机：{@code pending → accepted | rejected | revoked}，四者都是终态；
 * <b>过期不改状态</b>（判定一律用 {@code expire_at > now}），所以 {@code expired}
 * 只存在于文档描述里，不落库——多一个状态就多一条要维护的转换，而它并不能带来任何判定上的好处。
 *
 * <p>部分唯一索引 {@code ux_invite_pending} 保证"同一家庭对同一标识同时只有 1 条 pending"。
 */
@TableName("family_invite")
public class FamilyInvite {

    public static final String STATUS_PENDING = "pending";
    public static final String STATUS_ACCEPTED = "accepted";
    public static final String STATUS_REJECTED = "rejected";
    public static final String STATUS_REVOKED = "revoked";

    public static final String TYPE_PHONE = "phone";
    public static final String TYPE_EMAIL = "email";
    public static final String TYPE_USERNAME = "username";

    public static final String ROLE_PARENT = "parent";
    public static final String ROLE_KID = "kid";

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long familyId;
    private String inviteeType;
    private String inviteeValue;
    private Long inviteeUserId;
    private String presetRole;
    private Long childId;

    /**
     * 发起邀请时创建者顺手写的备注，对方接受时落到新成员行的 {@code family_member.remark}。
     *
     * <p> {@code null} 表示没填，空白串在用例层已归一成 {@code null}。只有创建者能看（被邀请人
     * 视角的列表接口恒回 null），拒绝 / 撤销 / 过期时随邀请一起作废。
     */
    private String remark;

    private String status;
    private Long expireAt;
    private Long createdBy;
    private Long createdAt;

    protected FamilyInvite() {
        // MP 需要
    }

    private FamilyInvite(long familyId, String inviteeType, String inviteeValue, Long inviteeUserId,
                         String presetRole, Long childId, String remark, long expireAt,
                         long createdBy, long now) {
        this.familyId = familyId;
        this.inviteeType = inviteeType;
        this.inviteeValue = inviteeValue;
        this.inviteeUserId = inviteeUserId;
        this.presetRole = presetRole;
        this.childId = childId;
        this.remark = remark;
        this.status = STATUS_PENDING;
        this.expireAt = expireAt;
        this.createdBy = createdBy;
        this.createdAt = now;
    }

    public static FamilyInvite of(long familyId, String inviteeType, String inviteeValue,
                                  Long inviteeUserId, String presetRole, Long childId,
                                  String remark, long expireAt, long createdBy, long now) {
        return new FamilyInvite(familyId, inviteeType, inviteeValue, inviteeUserId,
                presetRole, childId, remark, expireAt, createdBy, now);
    }

    public Long getId() {
        return id;
    }
}
