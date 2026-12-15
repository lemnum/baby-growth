package io.github.lemnum.growth.infrastructure.persistence.mapper;

import io.github.lemnum.growth.infrastructure.persistence.entity.SmsSendLog;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Param;

/** {@code sms_send_log} Mapper：频控计数必须查库，不能用内存。 */
public interface SmsSendLogMapper extends BaseMapper<SmsSendLog> {

    int countByPhoneSince(@Param("phone") String phone, @Param("since") long since);

    int countByIpSince(@Param("ip") String ip, @Param("since") long since);
}
