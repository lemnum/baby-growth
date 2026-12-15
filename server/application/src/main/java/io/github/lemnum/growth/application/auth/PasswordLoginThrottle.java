package io.github.lemnum.growth.application.auth;

import io.github.lemnum.growth.application.error.BizException;
import java.time.Clock;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 密码登录节流。
 *
 * <p>密码是唯一可以"离线慢慢试"的凭证，所以必须有成本。两条线同时限：
 * <ul>
 *   <li><b>按用户名</b>：5 分钟内失败 5 次就停一会儿。挡住针对某个账号的字典攻击</li>
 *   <li><b>按 IP</b>：1 小时内失败 20 次。挡住"换用户名一个个试"的撞库</li>
 * </ul>
 *
 * <p><b>只记失败，不记成功</b>：正常用户一天登录十次也不该被限。成功一次就清空该用户名的计数——
 * 本人登录成功本身就是"这不是爆破"的最强信号。
 *
 * <p><b>故意不锁账号</b>：锁账号会让攻击者用别人的用户名故意输错，把人锁在门外（拒绝服务）。
 * 这里只是限速，窗口过了自动恢复，代价是攻击者仍然可以每 5 分钟试 5 次——
 * 但配上 8 位以上密码和 IP 线，那个速度已经不具备可行性。
 *
 * <p><b>进程内实现的前提是单实例部署</b>。SQLite + 单机是这个项目的既定形态；
 * 将来多实例时这里必须换成 Redis 或库表，否则限流在实例间各算各的，等于没有。
 * 重启清零可以接受：重启窗口不是攻击面。
 */
@Component
public class PasswordLoginThrottle {

    private static final Logger log = LoggerFactory.getLogger(PasswordLoginThrottle.class);

    private static final int USER_MAX_FAIL = 5;
    private static final long USER_WINDOW_MILLIS = 5 * 60_000L;
    private static final int IP_MAX_FAIL = 20;
    private static final long IP_WINDOW_MILLIS = 60 * 60_000L;

    /** 条目上限：防止有人用随机用户名刷爆内存（每个 key 只存最近几次时间戳，量很小）。 */
    private static final int MAX_ENTRIES = 20_000;

    private final Map<String, Deque<Long>> failures = new ConcurrentHashMap<>();
    private final Clock clock;

    public PasswordLoginThrottle(Clock clock) {
        this.clock = clock;
    }

    /** 登录前调用。超限直接抛 429，不进入密码校验。 */
    public void checkBeforeAttempt(String username, String ip) {
        long now = clock.millis();
        assertUnderLimit(userKey(username), now, USER_MAX_FAIL, USER_WINDOW_MILLIS,
                "密码错误次数过多，请 5 分钟后再试");
        if (ip != null && !ip.isBlank()) {
            assertUnderLimit(ipKey(ip), now, IP_MAX_FAIL, IP_WINDOW_MILLIS,
                    "当前网络登录尝试过多，请稍后再试");
        }
    }

    /** 密码错、账号不存在，都记一次。 */
    public void recordFailure(String username, String ip) {
        long now = clock.millis();
        record(userKey(username), now, USER_WINDOW_MILLIS);
        if (ip != null && !ip.isBlank()) {
            record(ipKey(ip), now, IP_WINDOW_MILLIS);
        }
        if (failures.size() > MAX_ENTRIES) {
            purgeAll(now);
        }
    }

    /** 登录成功：这个用户名的失败计数没有意义了，直接清掉。IP 计数不动（它统计的是整个网络）。 */
    public void recordSuccess(String username) {
        failures.remove(userKey(username));
    }

    /**
     * 清空全部计数。
     *
     * <p>只给测试用：所有用例共用同一个来源 IP（MockMvc 的 127.0.0.1），
     * IP 线的 20 次会被前面用例吃光，后面全变 429——那是测试串扰，不是被测逻辑。
     * 生产环境不该调用它。
     */
    public void reset() {
        failures.clear();
    }

    // ------------------------------------------------------------------ 内部

    private void assertUnderLimit(String key, long now, int max, long windowMillis, String message) {
        Deque<Long> hits = failures.get(key);
        if (hits == null) {
            return;
        }
        synchronized (hits) {
            evictExpired(hits, now, windowMillis);
            if (hits.size() >= max) {
                long waitMillis = hits.peekFirst() + windowMillis - now;
                log.warn("密码登录被节流 key={} 失败次数={} 还需等待={}ms", key, hits.size(), waitMillis);
                throw BizException.tooManyRequests(6004,
                        message + "（约 " + Math.max(1, (waitMillis + 59_999) / 60_000) + " 分钟）");
            }
        }
    }

    private void record(String key, long now, long windowMillis) {
        Deque<Long> hits = failures.computeIfAbsent(key, k -> new ArrayDeque<>());
        synchronized (hits) {
            evictExpired(hits, now, windowMillis);
            hits.addLast(now);
        }
    }

    private static void evictExpired(Deque<Long> hits, long now, long windowMillis) {
        long threshold = now - windowMillis;
        while (!hits.isEmpty() && hits.peekFirst() < threshold) {
            hits.pollFirst();
        }
    }

    /** 全量清理：只保留还有未过期记录的 key。条目数超上限时才走一次，平时不需要。 */
    private void purgeAll(long now) {
        int before = failures.size();
        failures.entrySet().removeIf(entry -> {
            Deque<Long> hits = entry.getValue();
            synchronized (hits) {
                evictExpired(hits, now, IP_WINDOW_MILLIS);
                return hits.isEmpty();
            }
        });
        log.info("密码登录节流表清理：{} -> {}", before, failures.size());
    }

    private static String userKey(String username) {
        return "u:" + (username == null ? "" : username.toLowerCase());
    }

    private static String ipKey(String ip) {
        return "ip:" + ip;
    }
}
