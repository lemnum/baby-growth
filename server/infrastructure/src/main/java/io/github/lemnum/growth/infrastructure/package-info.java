/**
 * 基础设施层：持久化、外部服务、缓存等技术实现。
 *
 * <p>依赖规则：实现 {@code io.github.lemnum.growth.application} 中声明的端口，
 * 不允许被 application / adaptor 反向依赖。
 *
 * <p>持久化用 MyBatis-Plus（不是 JPA）。运行时数据库是 SQLite（文件库 + WAL + {@code busy_timeout=5000}，
 * 本期单实例），PostgreSQL 仅用于测试/对照验证。表结构以工作区 {@code ai_agents/docs/} 的产品文档为准，
 * 逻辑删除用 {@code deleted_seq}（0 有效，删除写自身 id），时间存 UTC 毫秒 {@code INTEGER}；
 * 现有 PostgreSQL/H2 脚本与 {@code t_family} 示例表是可重写的骨架，不要沿用。
 *
 * <p>SQL 只在本包：Mapper 接口在 {@code persistence.mapper}，手写 SQL 在 {@code resources/mapper}；
 * 新增实体要在 {@code PersistenceRuntimeHints} 登记反射，Mapper 在 {@code MybatisPlusConfig} 里显式声明为 Bean。
 */
package io.github.lemnum.growth.infrastructure;
