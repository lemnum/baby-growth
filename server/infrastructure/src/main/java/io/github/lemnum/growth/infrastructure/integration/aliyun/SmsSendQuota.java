package io.github.lemnum.growth.infrastructure.integration.aliyun;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 短信发送的每日硬上限：挡住"AccessKey 泄露 / 接口被刷"导致的失控账单。
 *
 * <p>与 {@code AuditQuota} 不同，这里超限<b>必须拒绝发送</b>——短信没有"待审"这种
 * 合法降级态：要么发出去，要么不发。挨个用户拒绝好过一晚上刷出几千块的账单。
 *
 * <p>为什么用内存计数：SQLite 只有一个写者，而短信发送是低频动作（每天几十条），
 * 为计数加一次写库不划算；重启清零是缺口，但重启是运维动作、不是攻击面。
 *
 * <p>日界线取东八区——用户在中国，账单和额度都按北京时间算。
 */
class SmsSendQuota {

    private static final Logger log = LoggerFactory.getLogger(SmsSendQuota.class);
    static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    private final int dailyLimit;
    private final Clock clock;

    private LocalDate day;
    private int used;
    private boolean warned;

    SmsSendQuota(int dailyLimit, Clock clock) {
        this.dailyLimit = dailyLimit;
        this.clock = clock.withZone(ZONE);
        this.day = LocalDate.now(this.clock);
    }

    /** 预占一条额度。返回 false 表示今天已经打满，调用方应拒绝发送。 */
    synchronized boolean tryReserve() {
        rollover();
        if (dailyLimit > 0 && used + 1 > dailyLimit) {
            if (!warned) {
                warned = true;
                log.warn("短信日发送额度已用尽（今日 {}/{}），后续发送一律拒绝。"
                                + "正常家庭用量碰不到这个上限；若出现请立刻查 AccessKey 与调用来源",
                        used, dailyLimit);
            }
            return false;
        }
        used++;
        return true;
    }

    /** 发送调用失败时归还额度——没送达的不该占着配额。 */
    synchronized void refund() {
        rollover();
        if (used > 0) {
            used--;
        }
    }

    synchronized int usage() {
        rollover();
        return used;
    }

    private void rollover() {
        LocalDate today = LocalDate.now(clock);
        if (today.equals(day)) {
            return;
        }
        day = today;
        used = 0;
        warned = false;
        log.info("短信额度进入新的一天 {}（上限 {}）", today, dailyLimit);
    }
}
