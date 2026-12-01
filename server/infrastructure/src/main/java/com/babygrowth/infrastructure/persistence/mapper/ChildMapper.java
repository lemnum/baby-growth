package com.babygrowth.infrastructure.persistence.mapper;

import com.babygrowth.application.model.Views.ChildBrief;
import com.babygrowth.application.model.Views.ChildView;
import com.babygrowth.infrastructure.persistence.entity.Child;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import java.util.List;
import org.apache.ibatis.annotations.Param;

/** {@code child} Mapper。 */
public interface ChildMapper extends BaseMapper<Child> {

    ChildView findChild(@Param("id") long id);

    int countByFamily(@Param("familyId") long familyId);

    /**
     * 一次取回多个家庭的宝宝（「我的家庭」列表用）。
     *
     * <p>{@code familyIds} 不能为空集合：MyBatis 会展开成 {@code IN ()}，SQLite 直接语法错误。
     * 空集合由调用方短路返回，不进这里。
     */
    List<ChildBrief> findBriefsByFamilies(@Param("familyIds") List<Long> familyIds);
}
