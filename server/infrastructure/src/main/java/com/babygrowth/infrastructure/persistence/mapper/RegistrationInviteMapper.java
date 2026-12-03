package com.babygrowth.infrastructure.persistence.mapper;

import com.babygrowth.application.model.Views.RegistrationInviteView;
import com.babygrowth.infrastructure.persistence.entity.RegistrationInvite;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import java.util.List;
import org.apache.ibatis.annotations.Param;

/**
 * {@code registration_invite} Mapper。
 *
 * <p>写走 {@link BaseMapper}，读一律走 XML：读必须带 {@code deleted_seq = 0}，
 * 而这套表用"删除时写自身 id"的逻辑删除，MP 的全局逻辑删除只能填固定值。
 */
public interface RegistrationInviteMapper extends BaseMapper<RegistrationInvite> {

    RegistrationInviteView findByCode(@Param("code") String code, @Param("now") long now);

    RegistrationInviteView findById(@Param("id") long id, @Param("now") long now);

    /** 管理端列表：未删除的全部，按创建时间倒序。 */
    List<RegistrationInviteView> list(@Param("now") long now, @Param("limit") int limit);

    /** 撤销。只有 pending 才能撤（已用完/已撤销的再撤没有意义）。 */
    int revoke(@Param("id") long id, @Param("now") long now);

    /**
     * 占用一次名额。CAS 写在 SQL 里：{@code used_count < max_uses} 才 +1。
     *
     * <p>不能"先查再写"：两个家人同时提交同一个一次性码时，先查后写会让两次都通过，
     * 一个本该只能进一个人的码进了两个人。
     */
    int consume(@Param("id") long id, @Param("now") long now);
}
