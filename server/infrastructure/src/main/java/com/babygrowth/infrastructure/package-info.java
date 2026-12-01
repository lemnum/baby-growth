/**
 * 基础设施层：持久化、外部服务、缓存等技术实现。
 *
 * <p>依赖规则：实现 {@code com.babygrowth.application} 中声明的端口，
 * 不允许被 application / adaptor 反向依赖。
 *
 * <p>P0 计划：接入 PostgreSQL + Spring Data JPA，落地 family / user / family_member /
 * baby / post / comment / growth_record / vaccine_record / milestone 九张表。
 */
package com.babygrowth.infrastructure;
