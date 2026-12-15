package io.github.lemnum.growth.application.audit;

import io.github.lemnum.growth.application.error.BizException;
import io.github.lemnum.growth.application.port.AuditPort;
import io.github.lemnum.growth.application.port.AuditPort.Verdict;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 档案图（宝宝头像/背景、家庭封面）的同步审核闸门。
 *
 * <p><b>审核发生在上传时、落盘之前</b>：这些图一旦写进 {@code child.avatar_file_id} /
 * {@code family.cover_file_id}，全家人立刻能看到，没有"仅作者可见"的中间态可供异步回填。
 * 所以调用方必须把 {@code judgeImage} 放在 {@code storage.store} <b>之前</b>——
 * 拿到 PASS 才允许落盘、记资产行；任何不通过的结果都是"这张图不存在"，
 * 既没有 fileId 也没有磁盘文件，客户端只能重选一张。
 *
 * <p><b>没有"待审"这一档</b>：审核端口保留 {@link Verdict#PENDING} 三态是给日记用的
 * （落库后只有作者看得见，后台补结论）。档案图这条路径上 PENDING 与 REJECT 一样按失败处理，
 * 绝不把"还没结论"翻译成"通过"。微信实现下图片恒为 PENDING（见 {@code WechatAuditClient}），
 * 因此档案图上传要求 {@code AUDIT_PROVIDER=tencent}；上线清单 C1 本就要求这样配。
 *
 * <p><b>为什么不在事务里调</b>：{@link AuditPort#judgeImage} 是一次 HTTP 往返，SQLite 只有一个写者。
 * 把网络 IO 放进事务会把整库写锁住（07 §0.3）。这里在写库之前调用，天生不在事务里。
 *
 * <p><b>额度不足也不放行</b>：日记可以"落库、停待审"来降级，因为内容只有作者看得见；
 * 档案图做不到，所以额度不足时直接拒绝本次上传，绝不为省钱跳过审核。
 */
@Component
public class ProfileImageAudit {

    private static final Logger log = LoggerFactory.getLogger(ProfileImageAudit.class);

    private final AuditPort audit;
    private final AuditQuota quota;
    private final AuditSubjectResolver subjects;

    public ProfileImageAudit(AuditPort audit, AuditQuota quota, AuditSubjectResolver subjects) {
        this.audit = audit;
        this.quota = quota;
        this.subjects = subjects;
    }

    /**
     * 这张图没拿到 PASS 就抛业务异常，调用方据此不写盘、不记资产行。
     *
     * <p>顺序：先占额度、再送审。送审失败（真实现应当内部降级为 PENDING，这里仍兜一层）
     * 也不当通过。传进来的是原始字节，读盘是上传用例的事——这里刻意不知道文件路径，
     * 免得有人把"审已落盘的图"误当成"审核闸门"。
     *
     * @param userId  上传者，openid 由它换——审核需要"谁发的"这个上下文
     * @param content 原始图片字节
     * @param mime    已嗅探出的真实类型，不是客户端声明的
     */
    public void requirePass(long userId, byte[] content, String mime) {
        if (!quota.tryReserve(0, 1)) {
            throw BizException.tooManyRequests(6005, "今日图片审核次数已用完，请稍后再试");
        }

        AuditPort.Result result;
        try {
            result = audit.judgeImage(content, mime, subjects.openidOf(userId));
        } catch (RuntimeException ex) {
            // 不吞成通过：审核实现挂了就是"没有结论"，与 PENDING 同样处理
            log.error("档案图审核调用失败，拒绝落盘 userId={} mime={}", userId, mime, ex);
            throw BizException.badRequest(1049, "图片审核暂不可用，请稍后再试");
        }
        if (result.verdict() == Verdict.PASS) {
            return;
        }
        String reason = result.reason();
        if (result.verdict() == Verdict.REJECT) {
            throw BizException.badRequest(1048,
                    reason == null || reason.isBlank() ? "图片未通过审核，请换一张" : reason);
        }
        // PENDING 在这条路径上就是"没审核过"：不落盘、不给 fileId
        throw BizException.badRequest(1049,
                reason == null || reason.isBlank() ? "图片审核未完成，请重试" : reason);
    }
}
