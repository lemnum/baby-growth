package io.github.lemnum.growth.application.family;

import io.github.lemnum.growth.application.error.BizException;
import io.github.lemnum.growth.application.model.Views.FamilyCapacity;
import io.github.lemnum.growth.application.model.Views.IdentityView;
import io.github.lemnum.growth.application.model.Views.InviteView;
import io.github.lemnum.growth.application.model.Views.MemberView;
import io.github.lemnum.growth.application.port.AuthStore;
import io.github.lemnum.growth.application.port.FamilyStore;
import io.github.lemnum.growth.application.port.InviteStore;
import io.github.lemnum.growth.common.domain.family.RemarkRules;
import java.time.Clock;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 邀请：发起、查看、撤销、接受、拒绝。
 *
 * <p>邀请是<b>单点定向</b>的（02 §3）：一条记录对应一个具体对象，接受一次即作废。
 * 所以这里的每个写操作都是 CAS，一条 pending 只能被消费一次——无论被接受、拒绝还是撤销。
 *
 * <p><b>没有"分享链接"</b>：家庭是私密的，链接一旦被转发就等于把家庭开放给外人。
 * 代价是没有推送（V1 无订阅消息），只能线下告知，这是产品上明写的缺口。
 * 但"发出去之后怎么样了"必须有答案——所以有 {@code scope=all} 的回执视图，
 * 让对方接受/拒绝/过期都能被邀请方看到（见 {@link #listSent}）。
 */
@Service
public class InviteService {

    private static final Logger log = LoggerFactory.getLogger(InviteService.class);

    private static final Pattern PHONE = Pattern.compile("^1[3-9]\\d{9}$");
    private static final Pattern EMAIL = Pattern.compile("^[\\w.+-]+@[\\w-]+(\\.[\\w-]+)+$");

    /** 邀请有效期（02 §3）。没有配置项：7 天是产品口径，不是运维参数。 */
    private static final long INVITE_TTL_MILLIS = 7L * 24 * 60 * 60 * 1000;

    /**
     * 回执窗口：只回看最近 30 天。
     *
     * <p>不设窗口的话，一个用了三年的家庭点开「已发出」会拉出全部历史邀请（大部分是早就处理完的），
     * 而用户真正想知道的是"我最近发的这几条怎么样了"。30 天也正好覆盖"7 天有效 + 一阵子后才想起来看"。
     */
    private static final long SENT_HISTORY_MILLIS = 30L * 24 * 60 * 60 * 1000;

    /** 回执条数上限。家庭上限 8 人，30 天内发不出 50 条，这个值只是兜底。 */
    private static final int SENT_HISTORY_LIMIT = 50;

    private final FamilyStore families;
    private final InviteStore invites;
    private final AuthStore auth;
    private final FamilyService familyService;
    private final TransactionTemplate tx;
    private final Clock clock;

    public InviteService(FamilyStore families, InviteStore invites, AuthStore auth,
                         FamilyService familyService, TransactionTemplate tx, Clock clock) {
        this.families = families;
        this.invites = invites;
        this.auth = auth;
        this.familyService = familyService;
        this.tx = tx;
        this.clock = clock;
    }

    /**
     * 发起邀请的入参（归一化之后）。
     *
     * <p>{@code remark} 是创建者顺手写的成员备注（"外婆""二姨"）：可空，空白归一为 null，
     * 最长 20 字；只存在邀请上，等对方接受时随新成员行一起落库。
     */
    public record InviteRequest(String inviteeType, String inviteeValue,
                                String presetRole, Long childId, String remark) {
    }

    public record CreateResult(long inviteId, long expireAt, String presetRole, Long childId) {
    }

    public record AcceptResult(long familyId, long memberId, String role) {
    }

    /**
     * 发起邀请（创建者）。
     *
     * <p>三种标识的可用性不同（02 §3），这里必须区分：
     * <ul>
     *   <li>{@code phone}：允许预邀请。对方没注册时 {@code inviteeUserId} 留空，
     *       他注册后靠身份匹配拿到邀请（见 {@link InviteStore#listPendingForUser}）。</li>
     *   <li>{@code username}：必须已存在。用户名是账号内生的标识，查不到就是没有这个人，
     *       允许预邀请等于让用户给一个不存在的账号发邀请，而对方永远不会知道。</li>
     *   <li>{@code email}：必须已注册且已绑定邮箱。当前没有绑定邮箱的入口，
     *       所以实际上只有后台建号时填过邮箱的账号可用——这一点在文档里明写了。</li>
     * </ul>
     */
    public CreateResult create(long userId, long familyId, InviteRequest request) {
        MemberView me = familyService.requireMember(familyId, userId, true);
        if (!me.owner()) {
            throw BizException.forbidden(3007, "只有家庭创建者可以邀请成员");
        }

        String type = normalizeType(request.inviteeType());
        String value = normalizeValue(type, request.inviteeValue());
        String role = normalizeRole(request.presetRole());
        // 备注与成员页的备注共用同一套口径（trim / 空白→null / 最长 20 字）；
        // 在创建邀请时就校验，不能等对方接受了才发现写不进去
        String remark = RemarkRules.normalizeAndValidate(request.remark());
        Long childId = request.childId();

        if ("kid".equals(role)) {
            if (childId == null) {
                throw BizException.badRequest(1021, "邀请小孩时必须指定宝宝档案");
            }
            // 反查归属：不信任前端同时传的 familyId 与 childId（08 §0.4.1）
            // 待删除的档案不能绑新账号——7 天后它就没了，绑上去只会留一个没有档案的小孩
            familyService.requireChildWritable(familyId, childId);
            if (families.isChildBound(childId)) {
                throw BizException.conflict(5008, "这个宝宝档案已经绑定了账号");
            }
        } else {
            // parent 邀请带 childId 没有意义，静默丢掉会比报错更让人困惑——
            // 前端以为"顺手指定了看哪个孩子"，结果什么都没发生
            if (childId != null) {
                throw BizException.badRequest(1021, "只有小孩邀请可以指定宝宝档案");
            }
        }

        FamilyCapacity capacity = families.findCapacity(familyId)
                .orElseThrow(() -> BizException.notFound(4004, "家庭不存在或你已不在该家庭中"));
        if (families.countActiveMembers(familyId) >= capacity.maxMembers()) {
            throw BizException.forbidden(3014, "家庭人数已满（上限 " + capacity.maxMembers() + " 人）");
        }

        Long inviteeUserId = resolveInviteeUserId(type, value);
        if (inviteeUserId != null) {
            if (inviteeUserId == userId) {
                throw BizException.badRequest(1020, "不能邀请自己");
            }
            if (families.findActiveMember(familyId, inviteeUserId).isPresent()) {
                throw BizException.conflict(5005, "对方已经是这个家庭的成员了");
            }
        }
        if (invites.existsPending(familyId, type, value)) {
            throw BizException.conflict(5007, "已经邀请过对方了，请等待对方处理");
        }

        long now = clock.millis();
        long expireAt = now + INVITE_TTL_MILLIS;
        long inviteId = invites.createInvite(familyId, type, value, inviteeUserId, role, childId,
                remark, expireAt, userId, now);
        log.info("邀请创建 familyId={} inviteId={} type={} role={} 已匹配账号={} 带备注={}",
                familyId, inviteId, type, role, inviteeUserId != null, remark != null);
        return new CreateResult(inviteId, expireAt, role, childId);
    }

    /**
     * 该家庭发出的邀请（创建者）。
     *
     * <p>{@code scope=pending}（默认）只给仍待处理且未过期的——就是"点了能撤销"的那几条。
     * {@code scope=all} 给近 30 天全部状态，也就是**邀请回执**：对方接受了、拒绝了、还是过期了。
     *
     * <p>为什么默认仍是 pending 而不是干脆只留一个全状态接口：撤销按钮只对 pending 有效，
     * 让调用方拿全量再自己筛，等于把"哪条能撤销"这个判断挪到前端，而它本来就在服务端算得准。
     */
    public List<InviteView> listSent(long userId, long familyId, String scope) {
        MemberView me = familyService.requireMember(familyId, userId, false);
        if (!me.owner()) {
            throw BizException.forbidden(3007, "只有家庭创建者可以查看已发出的邀请");
        }
        long now = clock.millis();
        String value = scope == null ? "" : scope.trim().toLowerCase();
        if (value.isEmpty() || "pending".equals(value)) {
            return invites.listPendingOfFamily(familyId, now);
        }
        if (!"all".equals(value)) {
            throw BizException.badRequest(1029, "scope 只能是 pending 或 all");
        }
        return invites.listRecentOfFamily(familyId, now - SENT_HISTORY_MILLIS, now, SENT_HISTORY_LIMIT);
    }

    /** 发给我的待处理邀请。全局接口，不挂家庭——用户可能同时被多个家庭邀请。 */
    public List<InviteView> listMine(long userId) {
        return invites.listPendingForUser(userId, clock.millis());
    }

    /** 撤销邀请（创建者）。 */
    public void revoke(long userId, long familyId, long inviteId) {
        MemberView me = familyService.requireMember(familyId, userId, true);
        if (!me.owner()) {
            throw BizException.forbidden(3007, "只有家庭创建者可以撤销邀请");
        }
        InviteView invite = invites.findInvite(inviteId, clock.millis())
                .orElseThrow(() -> BizException.notFound(4007, "邀请不存在或已失效"));
        if (invite.familyId() != familyId) {
            // 别家的邀请在我这个家庭的路径下被撤销：当成不存在，不泄漏"这个 id 真实存在"
            throw BizException.notFound(4007, "邀请不存在或已失效");
        }
        if (!invites.revokeInvite(inviteId, familyId, clock.millis())) {
            throw BizException.conflict(5006, "该邀请已被对方处理，无法撤销");
        }
        log.info("邀请撤销 familyId={} inviteId={} by={}", familyId, inviteId, userId);
    }

    /**
     * 接受邀请。全流程见 07 §4，四类并发都在这里落地：
     *
     * <pre>
     * 连点两次       → acceptInvite 的 CAS，第二次影响 0 行
     * 两个邀请同时接受、家庭刚好满员 → 插入后重算人数再判一次，超了整体回滚
     * 同一 child 被两个账号绑定  → 唯一约束兜底，捕获后 409
     * 邀请过期但正在点  → 判定用 expire_at > now，CAS 里也带一次
     * </pre>
     */
    public AcceptResult accept(long userId, long inviteId) {
        long now = clock.millis();
        InviteView invite = invites.findInvite(inviteId, now)
                .orElseThrow(() -> BizException.notFound(4007, "邀请不存在或已失效"));

        requireInvitee(userId, invite, now);

        FamilyCapacity capacity = families.findCapacity(invite.familyId())
                .orElseThrow(() -> BizException.notFound(4007, "邀请不存在或已失效"));
        if (!"active".equals(capacity.status())) {
            throw BizException.forbidden(3012, "该家庭已申请删除，仅可查看");
        }
        if (families.findActiveMember(invite.familyId(), userId).isPresent()) {
            throw BizException.conflict(5005, "你已经是这个家庭的成员了");
        }
        if (families.countActiveMembers(invite.familyId()) >= capacity.maxMembers()) {
            throw BizException.forbidden(3014, "家庭人数已满（上限 " + capacity.maxMembers() + " 人）");
        }
        if ("kid".equals(invite.presetRole())) {
            Long childId = invite.childId();
            if (childId == null) {
                throw BizException.notFound(4005, "宝宝档案不存在");
            }
            // 申请删除与接受邀请之间可能隔了几天：接邀请时再判一次待删除状态
            familyService.requireChildWritable(invite.familyId(), childId);
            if (families.isChildBound(childId)) {
                throw BizException.conflict(5008, "这个宝宝档案已经绑定了账号");
            }
            if (families.userHasBoundChild(invite.familyId(), userId)) {
                throw BizException.conflict(5008, "你在该家庭已经绑定了其他宝宝");
            }
        }

        try {
            AcceptResult result = tx.execute(status -> doAccept(userId, invite, now));
            log.info("邀请接受 inviteId={} familyId={} userId={} role={}",
                    inviteId, invite.familyId(), userId, invite.presetRole());
            return result;
        } catch (DuplicateKeyException ex) {
            // 唯一约束才是最后一道防线：先查后插在并发下仍有窗口
            throw BizException.conflict(5008, "这个宝宝档案已经绑定了账号");
        }
    }

    private AcceptResult doAccept(long userId, InviteView invite, long now) {
        long familyId = invite.familyId();
        // 邀请时预填的备注直接在插成员行时带上：一步入库，失败随事务整体回滚。
        // 备注仍是创建者私有（null / 20 字内由 create 保证，这里原样透传）
        long memberId = families.addMember(familyId, userId, invite.presetRole(), invite.remark(), now);

        if ("kid".equals(invite.presetRole()) && invite.childId() != null) {
            if (!families.bindChildAccount(familyId, invite.childId(), userId, userId, now)) {
                throw BizException.conflict(5008, "这个宝宝档案已经绑定了账号");
            }
            // "本人"是绑定自动写入的关系，不是用户手填的（02 §1）
            families.addRelation(familyId, memberId, invite.childId(), "本人", userId, now);
        }

        if (!invites.acceptInvite(invite.id(), memberId, now)) {
            // 事务回滚：上面插的成员行、绑定都会一起撤掉
            throw BizException.conflict(5006, "该邀请已被处理，请刷新后重试");
        }

        // 插入之后再数一次：两个邀请并发接受、家庭刚好只剩 1 个位置时，
        // 两个请求的"读时校验"都会通过，只有这里能拦住第二个
        families.recountMembers(familyId, now);
        int count = families.countActiveMembers(familyId);
        FamilyCapacity capacity = families.findCapacity(familyId).orElseThrow(
                () -> BizException.notFound(4004, "家庭不存在或你已不在该家庭中"));
        if (count > capacity.maxMembers()) {
            throw BizException.forbidden(3014, "家庭人数已满（上限 " + capacity.maxMembers() + " 人）");
        }

        return new AcceptResult(familyId, memberId, invite.presetRole());
    }

    /** 拒绝邀请（被邀请人）。不校验家庭状态：拒绝不影响任何人，冷静期也该能拒绝。 */
    public void reject(long userId, long inviteId) {
        long now = clock.millis();
        InviteView invite = invites.findInvite(inviteId, now)
                .orElseThrow(() -> BizException.notFound(4007, "邀请不存在或已失效"));
        requireInvitee(userId, invite, now);
        if (!invites.rejectInvite(inviteId, now)) {
            throw BizException.conflict(5006, "该邀请已被处理，请刷新后重试");
        }
        log.info("邀请拒绝 inviteId={} userId={}", inviteId, userId);
    }

    // ---------------------------------------------------------------- 内部

    /**
     * 校验"这条邀请是不是发给我的"。
     *
     * <p>不是我的话一律 4007（而不是 403）：告诉调用方"这条邀请确实存在，只是不是给你的"，
     * 等于确认了一个 inviteId 的有效性——inviteId 是自增的，能被遍历。
     */
    private void requireInvitee(long userId, InviteView invite, long now) {
        if (!"pending".equals(invite.status())) {
            throw BizException.conflict(5006, "该邀请已被处理，请刷新后重试");
        }
        if (invite.expireAt() <= now) {
            throw BizException.notFound(4007, "邀请已过期，请让对方重新邀请");
        }
        if (invite.inviteeUserId() != null) {
            if (invite.inviteeUserId() != userId) {
                throw BizException.notFound(4007, "邀请不存在或已失效");
            }
            return;
        }
        // 预邀请（对方当时还没注册）：按身份标识匹配
        String provider = invite.inviteeType();
        if (!"phone".equals(provider) && !"email".equals(provider)) {
            throw BizException.notFound(4007, "邀请不存在或已失效");
        }
        String identifier = auth.findIdentity(userId, provider)
                .map(IdentityView::identifier)
                .orElse(null);
        if (identifier == null || !identifier.equals(invite.inviteeValue())) {
            throw BizException.notFound(4007, "邀请不存在或已失效");
        }
    }

    private Long resolveInviteeUserId(String type, String value) {
        return switch (type) {
            case "phone" -> auth.findIdentity("phone", value).map(IdentityView::userId).orElse(null);
            case "email" -> {
                Optional<IdentityView> identity = auth.findIdentity("email", value);
                if (identity.isEmpty()) {
                    throw BizException.badRequest(1020, "该邮箱还没有绑定账号，请让对方先绑定后再邀请");
                }
                yield identity.get().userId();
            }
            default -> auth.findUserIdByUsername(value)
                    .orElseThrow(() -> BizException.badRequest(1020, "该用户名不存在"));
        };
    }

    private static String normalizeType(String type) {
        String value = type == null ? "" : type.trim().toLowerCase();
        return switch (value) {
            case "phone", "email", "username" -> value;
            default -> throw BizException.badRequest(1020, "被邀请对象类型只能是手机号、用户名或邮箱");
        };
    }

    /**
     * 归一化：手机号去空格与 +86 前缀，邮箱与用户名保持原样。
     *
     * <p>邮箱不做小写化：{@code Zhang@x.com} 与 {@code zhang@x.com} 在技术上可能指向同一个
     * 邮箱，但账号表里存的是什么就必须用什么匹配——擅自小写会匹配不到已绑定的大写邮箱。
     * 用户名同理（用户名是账号内生的标识，大小写敏感）。
     */
    private static String normalizeValue(String type, String raw) {
        String value = raw == null ? "" : raw.trim();
        if (value.isEmpty()) {
            throw BizException.badRequest(1020, "请填写被邀请人的手机号、用户名或邮箱");
        }
        if ("phone".equals(type)) {
            if (value.startsWith("+86")) {
                value = value.substring(3);
            }
            value = value.replace(" ", "").replace("-", "");
            if (!PHONE.matcher(value).matches()) {
                throw BizException.badRequest(1020, "手机号格式不正确");
            }
            return value;
        }
        if ("email".equals(type)) {
            if (!EMAIL.matcher(value).matches()) {
                throw BizException.badRequest(1020, "邮箱格式不正确");
            }
            return value;
        }
        if (value.length() > 32) {
            throw BizException.badRequest(1020, "用户名不存在");
        }
        return value;
    }

    private static String normalizeRole(String role) {
        String value = role == null ? "" : role.trim().toLowerCase();
        return switch (value) {
            case "parent", "relative", "kid" -> value;
            default -> throw BizException.badRequest(1021, "预设角色只能是家长、亲友或小孩");
        };
    }
}
