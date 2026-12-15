package io.github.lemnum.growth.application.port;

import io.github.lemnum.growth.application.model.Views.RegistrationInviteView;
import java.util.List;
import java.util.Optional;

/**
 * 注册邀请（平台级）的出站端口。
 *
 * <p>独立于 {@link AuthStore} 是因为它服务的是"准入"而不是"身份"：
 * 账号域关心 openid / 手机号怎么验证，这里关心"这个码还能不能用"。
 * 两者混在一个端口里，会让 AuthStore 的方法数继续膨胀，而它已经承载了 6 张表。
 */
public interface RegistrationInviteStore {

    long create(String code, String channel, String targetValue,
                int maxUses, long expireAt, long createdBy, long now);

    Optional<RegistrationInviteView> findByCode(String code, long now);

    Optional<RegistrationInviteView> findById(long id, long now);

    /**
     * 按绑定值找一条可用邀请（没撤、没过期、还有名额）。
     *
     * <p>给"手机号被邀请过吗"这一步用。多条命中时取最先到期的那条——先到期的先用掉，
     * 否则旧邀请会一直挂到过期，等于发了两次只用一次。
     */
    Optional<RegistrationInviteView> findUsableByTarget(String channel, String target, long now);

    List<RegistrationInviteView> list(long now, int limit);

    /** 撤销。返回 false 表示已经用过/已撤销（CAS 影响 0 行）。 */
    boolean revoke(long id, long now);

    /**
     * 占用一次名额并记下是谁用的。
     *
     * <p>返回 false 表示码已过期、已撤销或名额已满——三种情况调用方都当成
     * "这个码不能用了"，不需要区分：区分了反而会把"还有没有名额"这类内部状态漏给外部。
     */
    boolean consume(long id, long userId, long now);
}
