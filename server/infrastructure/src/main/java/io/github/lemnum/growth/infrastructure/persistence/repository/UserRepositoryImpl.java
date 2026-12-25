package io.github.lemnum.growth.infrastructure.persistence.repository;

import io.github.lemnum.growth.application.model.Views.PasswordCredential;
import io.github.lemnum.growth.application.model.Views.UserView;
import io.github.lemnum.growth.application.port.AuthStore;
import io.github.lemnum.growth.common.domain.auth.ActivateUser;
import io.github.lemnum.growth.common.domain.auth.BumpUserTokenVersion;
import io.github.lemnum.growth.common.domain.auth.ChangeNickname;
import io.github.lemnum.growth.common.domain.auth.ChangeUsername;
import io.github.lemnum.growth.common.domain.auth.DisableUser;
import io.github.lemnum.growth.common.domain.auth.SetUserPassword;
import io.github.lemnum.growth.common.domain.auth.User;
import io.github.lemnum.growth.common.domain.auth.UserMutation;
import io.github.lemnum.growth.common.domain.auth.UserRepository;
import io.github.lemnum.growth.common.domain.shared.DomainException;
import java.util.Optional;
import org.springframework.stereotype.Repository;

/**
 * 账号聚合仓储实现：复用 {@code AuthStore} 的既有行投影与带 CAS 的写语句。
 *
 * <p>用户名"只能修改一次"仍由 {@code updateUsername} 的 SQL CAS 保证（影响 0 行 → 3016）；
 * 占用检查先于 CAS（5012），顺序与改造前一致。
 */
@Repository
public class UserRepositoryImpl implements UserRepository {

    private final AuthStore store;

    public UserRepositoryImpl(AuthStore store) {
        this.store = store;
    }

    @Override
    public User find(long userId) {
        return store.findUser(userId).map(this::withPassword).orElse(null);
    }

    @Override
    public User findByUsername(String username) {
        return store.findUserIdByUsername(username)
                .flatMap(store::findUser)
                .map(this::withPassword)
                .orElse(null);
    }

    @Override
    public boolean existsByUsername(String username) {
        return store.usernameExists(username);
    }

    @Override
    public void save(User user) {
        for (UserMutation m : user.drainMutations()) {
            if (m instanceof ChangeNickname n) {
                store.updateNickname(user.id(), n.getNickname());
            } else if (m instanceof ChangeUsername u) {
                if (u.getDiffersFromCurrent() && store.usernameExists(u.getUsername())) {
                    throw DomainException.conflict(5012, "这个用户名已经被占用了");
                }
                if (!store.updateUsername(user.id(), u.getUsername(), u.getNow())) {
                    throw DomainException.forbidden(3016, "用户名只能修改一次");
                }
            } else if (m instanceof SetUserPassword p) {
                store.setPassword(user.id(), p.getHashedPassword(), p.getNow());
            } else if (m instanceof ActivateUser a) {
                store.activateUser(user.id(), a.getNow());
            } else if (m instanceof DisableUser d) {
                store.deactivateUser(user.id(), d.getNow());
            } else if (m instanceof BumpUserTokenVersion) {
                store.bumpTokenVersion(user.id());
            } else {
                throw new IllegalStateException("未支持的账号聚合写指令：" + m);
            }
        }
    }

    private User withPassword(UserView view) {
        Optional<PasswordCredential> credential = store.findPasswordCredentialOfUser(view.id());
        return User.reconstruct(view.id(), view.username(), view.nickname(), view.status(),
                view.tokenVersion(), credential.map(PasswordCredential::credential).orElse(null));
    }
}
