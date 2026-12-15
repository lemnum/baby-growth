package io.github.lemnum.growth.application.port;

/**
 * 密码哈希端口。
 *
 * <p>只做"把明文变成可存储的串"和"验一下对不对"，不涉及任何业务判定。
 * 放在端口层是因为 application 需要校验密码，但不该知道用的是 PBKDF2 还是 BCrypt——
 * 将来换算法只换实现，所有调用点不动。
 *
 * <p><b>为什么不用 Spring Security 的 {@code PasswordEncoder}</b>：构建是离线的
 * （{@code --offline}，maven 仓库连不通），加一个依赖就得先解决依赖本身。
 * JDK 自带 {@code PBKDF2WithHmacSHA256}，OWASP 明确推荐，够用且零依赖。
 */
public interface PasswordHasher {

    /**
     * 生成哈希串。同一密码每次结果都不同（盐随机），所以<b>不能用 {@code equals} 比两次哈希</b>，
     * 校验一律走 {@link #matches}。
     */
    String hash(String rawPassword);

    /**
     * 校验。哈希串格式不对、算法不认识，一律返回 {@code false} 而不是抛异常——
     * 库里出现一条脏数据不该让整个登录接口 500。
     */
    boolean matches(String rawPassword, String encodedPassword);
}
