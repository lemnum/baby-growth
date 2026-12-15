package io.github.lemnum.growth.infrastructure.persistence.mapper;

import io.github.lemnum.growth.application.model.Views.LoginTicket;
import io.github.lemnum.growth.infrastructure.persistence.entity.LoginSession;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Param;

/** {@code login_session} Mapper。阶段推进用单条 UPDATE，不做读改写。 */
public interface LoginSessionMapper extends BaseMapper<LoginSession> {

    LoginTicket findByTicket(@Param("ticket") String ticket);

    int updateStage(@Param("id") long id, @Param("stage") String stage,
                    @Param("phone") String phone, @Param("userId") Long userId,
                    @Param("now") long now);
}
