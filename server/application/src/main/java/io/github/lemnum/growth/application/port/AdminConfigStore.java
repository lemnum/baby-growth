package io.github.lemnum.growth.application.port;

import io.github.lemnum.growth.application.model.Views.AdminConfigItem;
import java.util.List;
import java.util.Optional;

/**
 * 管理端配置读写端口。
 *
 * <p>与只读的 {@link SystemConfigPort} 分开，是为了让"能改配置"这件事在类型上就显眼：
 * 业务代码只能拿到 {@code value(key)}，改配置必须显式声明依赖这个端口。
 *
 * <p>白名单不在这里——它属于业务规则（哪些键可以改、值域多少），放在用例层；
 * 这个端口只负责读写，拿到什么键就写什么键，因此<b>调用方必须先校验</b>。
 */
public interface AdminConfigStore {

    /** 库里的全部配置行（含不在白名单里的），按 key 升序。 */
    List<AdminConfigItem> list();

    Optional<AdminConfigItem> find(String key);

    /**
     * 有则改、无则插。
     *
     * <p>{@code value_type} 只在插入时用得上：改值不该顺手把类型改掉——
     * 类型是迁移定义的事实，运营只改值。
     */
    boolean upsert(String key, String value, String valueType, String remark,
                   Long operatorId, long now);
}
