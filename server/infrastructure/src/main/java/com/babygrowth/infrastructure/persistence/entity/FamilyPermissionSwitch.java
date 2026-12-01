package com.babygrowth.infrastructure.persistence.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

/**
 * {@code family_permission_switch} 家庭开关（5 项，建家庭时插 5 行）。
 *
 * <p>只有这 5 项可配，且可配清单写死在代码常量里（{@code FAMILY_SWITCHABLE_PERMS}），
 * 不放进 {@code sys_permission} 的列——加列等于允许运行时改开关机制本身。
 */
@TableName("family_permission_switch")
public class FamilyPermissionSwitch {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long familyId;
    private String permCode;
    private Integer allowParent;
    private Integer allowKid;
    private Long updatedBy;
    private Long updatedAt;

    protected FamilyPermissionSwitch() {
        // MP 需要
    }

    private FamilyPermissionSwitch(Long familyId, String permCode, int allowParent, int allowKid, long now) {
        this.familyId = familyId;
        this.permCode = permCode;
        this.allowParent = allowParent;
        this.allowKid = allowKid;
        this.updatedAt = now;
    }

    public static FamilyPermissionSwitch of(long familyId, String permCode,
                                            boolean allowParent, boolean allowKid, long now) {
        return new FamilyPermissionSwitch(familyId, permCode, allowParent ? 1 : 0, allowKid ? 1 : 0, now);
    }
}
