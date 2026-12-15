/**
 * 应用层：用例编排与端口定义。
 *
 * <p>依赖规则：
 * <ul>
 *   <li>只依赖 Spring 基础能力，不依赖 Web、不依赖数据库驱动；</li>
 *   <li>对外暴露用例接口与出参 DTO，供 adaptor 调用；</li>
 *   <li>需要的持久化、外部服务以接口（端口）形式声明，由 infrastructure 实现。</li>
 * </ul>
 *
 * <p>用例范围以工作区的 {@code ai_agents/docs/} 产品文档为准：微信静默登录（openid）与手机号短信验证码、
 * 家庭与成员、宝宝档案（统一称「宝宝档案」，对应 {@code child}）、成长日记与互动。
 * 当前骨架只实现了健康检查用例，其余按文档重写时补上。
 */
package io.github.lemnum.growth.application;
