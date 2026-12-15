package io.github.lemnum.growth.application.port;

/**
 * 出站端口：数据库连通性探活。
 *
 * <p>由 infrastructure 实现（真去库里跑一条语句），adaptor 的 {@code /api/health/db}
 * 只负责把结果翻译成 HTTP 状态码。这样 adaptor 不用知道 JDBC / MyBatis 的存在，
 * 也顺便验证了「端口写在 application、实现在 infrastructure」这条依赖规则。
 */
public interface DatabaseHealthPort {

    /**
     * 向数据库发起一次最轻量的往返查询。
     *
     * @return true 表示数据库可读写；false 表示连不上或查询失败（已记录日志）
     */
    boolean databaseReachable();
}
