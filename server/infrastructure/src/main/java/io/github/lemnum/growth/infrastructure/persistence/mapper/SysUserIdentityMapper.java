package io.github.lemnum.growth.infrastructure.persistence.mapper;

import io.github.lemnum.growth.application.model.Views.IdentityView;
import io.github.lemnum.growth.infrastructure.persistence.entity.SysUserIdentity;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import java.util.List;
import org.apache.ibatis.annotations.Param;

/** {@code sys_user_identity} Mapper。 */
public interface SysUserIdentityMapper extends BaseMapper<SysUserIdentity> {

    IdentityView findIdentity(@Param("provider") String provider, @Param("identifier") String identifier);

    IdentityView findByUserAndProvider(@Param("userId") long userId, @Param("provider") String provider);

    /**
     * 某用户某通道的**全部**有效凭证。
     *
     * <p>{@link #findByUserAndProvider} 只取最新一条，够用于"有没有绑"的判定；
     * 换绑时要退役所有旧的（用户可能先后绑过两个微信，两行都是有效状态），必须取全集。
     */
    List<IdentityView> findByUserAndProviderAll(@Param("userId") long userId,
                                                @Param("provider") String provider);

    /**
     * 软删一条凭证：{@code deleted_seq + 1}，不是物理删除。
     *
     * <p>唯一索引是 {@code (provider, identifier, deleted_seq)}，退役的行 seq 变成 1，
     * 同一 identifier 之后还能重新插一行 seq=0——这正是"解绑后重新绑回来"要的语义。
     */
    int retire(@Param("id") long id, @Param("now") long now);
}
