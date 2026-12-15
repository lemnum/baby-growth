package io.github.lemnum.growth.application.audit;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 审核调用的每日配额：挡住"账号被盗 / 接口被刷"导致的失控账单。
 *
 * <p><b>为什么需要它</b>：内容安全是按调用次数计费的产品，而它<b>没有"用量封顶"功能</b>
 * （中文文档里搜「封顶」只命中 EdgeOne/CDN，没有内容安全）。后付费日结意味着
 * 调用多少算多少，超额不会报错、不会自动停，只会出账单。所以平台侧无刹车，
 * 唯一能真正刹住的就是"在发起调用之前说不"——也就是这个类。
 *
 * <p><b>配额决定的是"送不送审"，不是"让不让发"</b>。这点改过一次，代价不小：
 * 最初配额超限直接抛 429 拒绝发布，结果是用户写了一整段内容、什么都没存下。
 * 正确的降级是<b>照常落库、状态停在待审、一次外部调用都不发</b>——
 * 用户的东西不能因为我们的成本控制而丢掉，何况"待审"本来就是这套系统里合法的一态。
 *
 * <p>所以调用方拿到 false 时该做的是：<b>跳过送审</b>，不是拒绝请求。
 *
 * <p><b>为什么在调用前计数而不是调用后</b>：腾讯云按<b>发起</b>计费，失败、超时、
 * 内容违规都算一次。等拿到结果再计数，等于用"已花的钱"去判断"还能不能花"，
 * 并发下必然冲过上限。
 *
 * <p><b>为什么是内存计数而不是落库</b>：SQLite 只有一个写者（07 §0.3），
 * 而审核在每条日记、每条评论、每张图片上都会触发，是仅次于读的高频动作。
 * 给它加一次写库，收益是"重启不清零"，代价是把整个库的写锁交给它。
 * 重启能重置额度确实是缺口，但重启是运维动作、不是攻击面——攻击者刷不出重启。
 *
 * <p><b>上限怎么定</b>：默认文本 500 / 图片 100，是真实用量（每天几十条）的十倍以上，
 * 正常用户永远碰不到；而被打满一天的损失上限是 {@code 500×0.0025 + 100×0.0025 ≈ 1.5 元}。
 * 想让"打满"更贵一点就调高，想更保守就调低。设 {@code <= 0} 表示不限制（本地压测用）。
 *
 * <p><b>日界线是东八区</b>：容器里通常是 UTC，所以这里显式 {@code withZone}，
 * 不能用 {@code LocalDate.now()} 的默认时区——那会让日期在北京时间 08:00 才翻滚，
 * 用户早上发的第一条就撞上前一天的额度。
 */
@Component
public class AuditQuota {

    private static final Logger log = LoggerFactory.getLogger(AuditQuota.class);

    /** 日界线时区。用户在中国，额度就该按北京时间算。 */
    static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    private final int textLimit;
    private final int imageLimit;
    private final Clock clock;

    private LocalDate day;
    private int textUsed;
    private int imageUsed;
    /** 每天只告警一次：被刷的时候每次调用都打一条，会把日志淹掉，反而看不见。 */
    private boolean warned;

    public AuditQuota(@Value("${app.audit.daily-text-limit:500}") int textLimit,
                      @Value("${app.audit.daily-image-limit:100}") int imageLimit,
                      Clock clock) {
        this.textLimit = textLimit;
        this.imageLimit = imageLimit;
        this.clock = clock.withZone(ZONE);
        this.day = LocalDate.now(this.clock);
    }

    /**
     * 一次性预占"一条日记/评论所需的全部额度"。
     *
     * <p>整批判断而不是逐次扣：一条日记要审标题、正文、N 张图，逐次扣会出现
     * "标题扣到了、正文没扣到"的半截状态——一半内容审了、一半没审，比整条不审更难解释。
     *
     * @param textCount  本次要发起的文本审核次数（标题 1 + 正文 1 + 评论 1）
     * @param imageCount 本次要发起的图片审核次数
     * @return true 表示额度够、已扣减，可以送审；false 表示今天不够了，<b>跳过送审</b>，
     *         内容照常落库并停在待审
     */
    public synchronized boolean tryReserve(int textCount, int imageCount) {
        rollover();
        int nextText = textUsed + Math.max(textCount, 0);
        int nextImage = imageUsed + Math.max(imageCount, 0);
        boolean textOk = textLimit <= 0 || nextText <= textLimit;
        boolean imageOk = imageLimit <= 0 || nextImage <= imageLimit;
        if (!textOk || !imageOk) {
            if (!warned) {
                warned = true;
                log.warn("审核额度已用尽（今日文本 {}/{}，图片 {}/{}），后续内容只落库不送审。"
                                + "若是异常流量请检查发布接口的调用来源；正常用量下这条日志说明上限配得太低",
                        textUsed, textLimit, imageUsed, imageLimit);
            }
            return false;
        }
        textUsed = nextText;
        imageUsed = nextImage;
        return true;
    }

    /** 当天已用量，{@code [文本, 图片]}。给排查用，不参与判断。 */
    public synchronized int[] usage() {
        rollover();
        return new int[] {textUsed, imageUsed};
    }

    /** 跨天清零。放在每个入口而不是定时任务：没有流量就不消耗额度，也就不需要清零。 */
    private void rollover() {
        LocalDate today = LocalDate.now(clock);
        if (today.equals(day)) {
            return;
        }
        day = today;
        textUsed = 0;
        imageUsed = 0;
        warned = false;
        log.info("审核配额进入新的一天 {}（文本上限 {}，图片上限 {}）", today, textLimit, imageLimit);
    }
}
