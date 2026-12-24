package io.github.lemnum.growth.common.domain.shared

/**
 * 领域事件：聚合在状态变化时记录、由用例层在事务提交后同步消费。
 *
 * <p>本期只做**进程内钩子**（不建 outbox 表、不引消息队列）：单实例 SQLite 下，
 * 事件的用途是"把通知/审计从服务流程里解耦出来"，不是跨进程投递；
 * 将来要异步化再换实现，接口不变。事件只带发生时刻与业务标识，不带持久化行模型。
 */
interface DomainEvent {
    /** 事件发生时刻（epoch 毫秒，取自用例层注入的时钟）。 */
    val occurredAt: Long
}
