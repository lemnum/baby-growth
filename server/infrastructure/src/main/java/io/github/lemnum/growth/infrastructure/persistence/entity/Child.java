package io.github.lemnum.growth.infrastructure.persistence.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

/**
 * {@code child} 宝宝档案。
 *
 * <p>{@code birthday} 存 {@code 'YYYY-MM-DD'} 字符串，不是毫秒时间戳（08 D2）：
 * 生日是日历日，存毫秒必须选时区原点，任何按 UTC 格式化都会显示成前一天，
 * 而"这条记录发生时孩子多大"整个产品都依赖它。
 */
@TableName("child")
public class Child {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long familyId;
    private String name;
    private String gender;
    private String birthday;
    private Long avatarFileId;
    private Integer birthOrder;
    private Integer sortOrder;
    private Long backgroundFileId;
    private Long createdBy;
    private Long createdAt;

    /** 自增主键：插入后由 MyBatis-Plus 回填，用例层用它串后续写入。 */
    public Long getId() {
        return id;
    }

    protected Child() {
        // MP 需要
    }

    private Child(Long familyId, String name, String gender, String birthday,
                  int birthOrder, int sortOrder, Long createdBy, long now) {
        this.familyId = familyId;
        this.name = name;
        this.gender = gender;
        this.birthday = birthday;
        this.birthOrder = birthOrder;
        this.sortOrder = sortOrder;
        this.createdBy = createdBy;
        this.createdAt = now;
    }

    public static Child of(long familyId, String name, String gender, String birthday,
                           int birthOrder, int sortOrder, long createdBy, long now) {
        return new Child(familyId, name, gender, birthday, birthOrder, sortOrder, createdBy, now);
    }
}
