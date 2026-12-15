package io.github.lemnum.growth.infrastructure.persistence.mapper;

import io.github.lemnum.growth.application.model.Views.MeView;
import io.github.lemnum.growth.application.model.Views.PasswordCredential;
import io.github.lemnum.growth.application.model.Views.UserView;
import io.github.lemnum.growth.infrastructure.persistence.entity.SysUser;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Param;

/**
 * {@code sys_user} Mapper。
 *
 * <p>写走 {@link BaseMapper}，读一律走 XML：读必须带 {@code deleted_seq = 0}，
 * 而这套表用「删除时写自身 id」的逻辑删除，MyBatis-Plus 的全局逻辑删除只能填固定值，
 * 表达不了，所以不用 {@code @TableLogic}，改成显式 SQL。
 */
public interface SysUserMapper extends BaseMapper<SysUser> {

    UserView findUser(@Param("id") long id);

    int countByUsername(@Param("username") String username);

    /**
     * 按用户名查 id（用户名邀请要先把人找出来）。
     *
     * <p>大小写敏感：用户名是账号内生的标识，{@code Zhang} 和 {@code zhang} 是两个账号。
     * 归一化成小写再查会匹配到错的人，从而把邀请发给一个不相干的账号。
     */
    Long findIdByUsername(@Param("username") String username);

    /** pending → active（管理员建号的用户首次验证码登录）。 */
    int activate(@Param("id") long id, @Param("now") long now);

    int touchLogin(@Param("id") long id, @Param("now") long now);

    /**
     * 会话版本号 +1：换绑微信 / 带绑定的密码登录后调用。
     *
     * <p>它让"换绑"变成真的换锁：之前签发的所有 token 在下一个请求就会被拦截器拒掉，
     * 而不是等到过期（默认 7 天）。自增而不是赋固定值，是为了并发换绑时后一次也能生效。
     */
    int bumpTokenVersion(@Param("id") long id);

    /**
     * 注销：{@code active|pending → disabled}，同时记下时间。
     *
     * <p><b>为什么不删行</b>：注销只停用账号，不碰内容——日记、评论都还属于家庭，
     * 删账号等于把家人的回忆一起删掉。数据清理由后续定时任务按 {@code disabled_at} 到期处理。
     *
     * <p><b>为什么条件是 {@code status != 'disabled'}</b>：重复提交要幂等。
     * 第二次点的时候返回 0 行，用例层据此知道"已经是这个状态"，不必报错给用户。
     */
    int deactivate(@Param("id") long id, @Param("now") long now);

    /** 「我的」页读模型：把注册来源与改名次数一起带出来，省一次往返。 */
    MeView findMe(@Param("id") long id);

    /**
     * 改用户名（CAS：只在从未改过时成功）。
     *
     * <p>用 {@code username_change_count = 0} 做条件而不是先查再写：两个端同时点保存时，
     * 先查后写会让两次都成功，第二次静默覆盖第一次，而"只能改一次"就失效了。
     */
    int updateUsername(@Param("id") long id, @Param("username") String username, @Param("now") long now);

    int updateNickname(@Param("id") long id, @Param("nickname") String nickname);

    /**
     * 按用户名取密码凭证（含账号状态，省一次查 user）。
     *
     * <p>返回空有两种含义：<b>没有这个用户名</b>，或<b>这个账号没设过密码</b>。
     * 调用方必须把两者当成同一个结果对外（"用户名或密码不正确"）——
     * 分开报等于告诉爆破者"这个用户名存在，只是没设密码"。
     */
    PasswordCredential findPasswordCredential(@Param("username") String username);

    /** 按 userId 取密码凭证：改密时校验旧密码用（用户名可能刚被改过，不能再按用户名查）。 */
    PasswordCredential findPasswordCredentialOfUser(@Param("userId") long userId);

    /**
     * 写密码凭证（有则改、无则插）。
     *
     * <p>{@code identifier} 存 userId 而不是用户名：密码属于账号，改名不该碰它。
     */
    int upsertPassword(@Param("userId") long userId,
                       @Param("credential") String credential,
                       @Param("now") long now);
}
