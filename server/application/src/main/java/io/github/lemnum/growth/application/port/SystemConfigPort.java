package io.github.lemnum.growth.application.port;

/**
 * {@code system_config} 的只读端口。
 *
 * <p>为什么单独拆一个端口，而不是复用 {@code AuthStore.config}：配置不是账号域的东西。
 * 回收站保留天数、审核超时阈值、配额口径都要读它，挂在账号端口上等于逼每个域都依赖账号。
 *
 * <p>只读：改配置是运营动作（08 §8.4），不走接口。
 */
public interface SystemConfigPort {

    /** 原样返回值；key 不存在返回 {@code null}，默认值由用例层给。 */
    String value(String key);
}
