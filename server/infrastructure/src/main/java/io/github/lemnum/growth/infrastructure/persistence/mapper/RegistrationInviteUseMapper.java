package io.github.lemnum.growth.infrastructure.persistence.mapper;

import io.github.lemnum.growth.infrastructure.persistence.entity.RegistrationInviteUse;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;

/**
 * {@code registration_invite_use} Mapper。
 *
 * <p>只有写入，没有查询：这张表是审计用途，出事时直接查库，不需要在应用里读它。
 */
public interface RegistrationInviteUseMapper extends BaseMapper<RegistrationInviteUse> {
}
