package com.babygrowth.infrastructure.persistence.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;

/**
 * 家庭表 {@code t_family} 的持久化对象。
 *
 * <p>约定（新表照抄）：
 * <ul>
 *   <li>主键 {@link IdType#ASSIGN_ID}：雪花 ID，Long 存库、序列化成字符串给前端，避免 JS 精度丢失；</li>
 *   <li>{@code create_time} / {@code update_time} 由 {@code AuditMetaObjectHandler} 自动填充，业务代码不要手写；</li>
 *   <li>{@link TableLogic}：逻辑删除，全局配置里已把 {@code deleted} 声明成删除标记。</li>
 * </ul>
 *
 * <p>这里不用 Lombok：native 镜像不需要额外注解处理器，报错栈也更干净。
 */
@TableName("t_family")
public class FamilyEntity {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;

    /** 家庭名称，如「小满的家」。 */
    private String name;

    /** 邀请码，家人用它加入家庭。 */
    private String inviteCode;

    /** 创建者的用户 ID。 */
    private Long createdBy;

    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createTime;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updateTime;

    /** 0 未删除，1 已删除。 */
    @TableLogic
    private Integer deleted;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getInviteCode() {
        return inviteCode;
    }

    public void setInviteCode(String inviteCode) {
        this.inviteCode = inviteCode;
    }

    public Long getCreatedBy() {
        return createdBy;
    }

    public void setCreatedBy(Long createdBy) {
        this.createdBy = createdBy;
    }

    public LocalDateTime getCreateTime() {
        return createTime;
    }

    public void setCreateTime(LocalDateTime createTime) {
        this.createTime = createTime;
    }

    public LocalDateTime getUpdateTime() {
        return updateTime;
    }

    public void setUpdateTime(LocalDateTime updateTime) {
        this.updateTime = updateTime;
    }

    public Integer getDeleted() {
        return deleted;
    }

    public void setDeleted(Integer deleted) {
        this.deleted = deleted;
    }

    @Override
    public String toString() {
        return "FamilyEntity{id=" + id
                + ", name='" + name + '\''
                + ", inviteCode='" + inviteCode + '\''
                + ", createdBy=" + createdBy
                + ", deleted=" + deleted
                + '}';
    }
}
