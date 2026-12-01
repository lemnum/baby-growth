package com.babygrowth.infrastructure.persistence.mapper;

import com.babygrowth.application.model.Views.ChildView;
import com.babygrowth.infrastructure.persistence.entity.Child;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Param;

/** {@code child} Mapper。 */
public interface ChildMapper extends BaseMapper<Child> {

    ChildView findChild(@Param("id") long id);

    int countByFamily(@Param("familyId") long familyId);
}
