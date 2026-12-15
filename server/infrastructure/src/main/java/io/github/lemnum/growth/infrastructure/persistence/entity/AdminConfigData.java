package io.github.lemnum.growth.infrastructure.persistence.entity;

/**
 * {@code system_config} 的原始行。
 *
 * <p>{@code label} / {@code hint} 不存库：它们是产品文案，跟着代码版本走。
 * 存库就得为"改一句说明文字"跑一次迁移，那是把文案当数据。
 */
public record AdminConfigData(String key, String value, String valueType, String remark,
                              Long updatedBy, long updatedAt) {
}
