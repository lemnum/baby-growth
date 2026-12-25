package io.github.lemnum.growth.common.domain.auth

/**
 * 密码登录节流的口径：按用户名 5 分钟 5 次失败、按 IP 1 小时 20 次失败。
 *
 * <p>只记失败不记成功；故意不锁账号（锁账号会被用来做拒绝服务），窗口过了自动恢复。
 * 计数容器仍是进程内实现（单实例 SQLite 部署的既定形态，见 `PasswordLoginThrottle`）。
 */
object LoginThrottlePolicy {

    const val USER_MAX_FAIL: Int = 5
    const val USER_WINDOW_MILLIS: Long = 5 * 60_000L
    const val IP_MAX_FAIL: Int = 20
    const val IP_WINDOW_MILLIS: Long = 60 * 60_000L

    /** 计数表条目上限：防止随机用户名刷爆内存。 */
    const val MAX_ENTRIES: Int = 20_000

    @JvmStatic
    fun isBlocked(failures: Int, maxFail: Int): Boolean = failures >= maxFail

    /** 窗口过期阈值：早于它的失败记录不再计入。 */
    @JvmStatic
    fun windowThreshold(now: Long, windowMillis: Long): Long = now - windowMillis

    /** 最早一次失败滑出窗口还需等待的时间；下界 0。 */
    @JvmStatic
    fun waitMillis(firstFailureAt: Long, now: Long, windowMillis: Long): Long =
        maxOf(0L, firstFailureAt + windowMillis - now)

    /** 向上取整到分钟（至少 1），用于提示文案"约 N 分钟"。 */
    @JvmStatic
    fun waitMinutes(waitMillis: Long): Long = maxOf(1L, (waitMillis + 59_999L) / 60_000L)
}

/** 短信验证码口径：6 位码、5 次错误即置已用。 */
object SmsCodePolicy {

    const val CODE_LENGTH: Int = 6
    const val MAX_VERIFY_FAIL: Int = 5

    /** 哈希比对（存的是 `sha256(phone + ":" + code)`，明文不落库）。 */
    @JvmStatic
    fun isCorrect(storedHash: String?, expectedHash: String?): Boolean =
        storedHash != null && storedHash == expectedHash

    /** 本次失败后是否达到上限、需要把验证码置成已用（防同一码被继续爆破）。 */
    @JvmStatic
    fun exhaustedAfterFailure(verifyFailCount: Int): Boolean =
        verifyFailCount + 1 >= MAX_VERIFY_FAIL
}

/** 登录票据有效期判定：`expire_at < now` 即失效（等于当刻仍有效）。 */
object LoginTicketPolicy {

    @JvmStatic
    fun isExpired(expireAt: Long, now: Long): Boolean = expireAt < now
}
