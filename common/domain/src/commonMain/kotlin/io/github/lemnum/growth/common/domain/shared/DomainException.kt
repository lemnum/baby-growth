package io.github.lemnum.growth.common.domain.shared

/**
 * 领域错误的语义分类：由 adaptor 统一映射成 HTTP 状态，领域层不感知 HTTP。
 *
 * <p>业务码沿用 `docs/api/README.md` §4 的既有分段（1xxx 参数 … 6xxx 频控），
 * 这样领域规则抛出的错误码与服务端契约是同一套，不需要在两层之间再维护映射表。
 */
enum class DomainErrorKind {
    VALIDATION,
    UNAUTHENTICATED,
    FORBIDDEN,
    NOT_FOUND,
    CONFLICT,
}

/**
 * 领域层业务异常：携带对外业务码、文案与语义分类。
 *
 * <p>由 `server:adaptor` 的全局错误处理器翻译成 `{code,message}`；
 * 用例层不捕获、不再包一层异常，避免每个规则出现"调用—捕获—重抛"的样板。
 */
open class DomainException(
    val code: Int,
    message: String,
    val kind: DomainErrorKind = DomainErrorKind.VALIDATION,
) : RuntimeException(message)
