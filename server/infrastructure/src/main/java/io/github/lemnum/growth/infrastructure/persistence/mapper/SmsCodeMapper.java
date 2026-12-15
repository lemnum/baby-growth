package io.github.lemnum.growth.infrastructure.persistence.mapper;

import io.github.lemnum.growth.application.model.Views.SmsCodeView;
import io.github.lemnum.growth.infrastructure.persistence.entity.SmsCode;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Param;

/** {@code sms_code} Mapper。消费与失败计数都是 CAS，杜绝并发下重复消费。 */
public interface SmsCodeMapper extends BaseMapper<SmsCode> {

    SmsCodeView findActive(@Param("phone") String phone, @Param("scene") String scene, @Param("now") long now);

    /** 只有 {@code used_at IS NULL} 的行能被消费；返回 0 表示并发下已被别人用掉。 */
    int consume(@Param("id") long id, @Param("now") long now);

    int incrementFail(@Param("id") long id);
}
