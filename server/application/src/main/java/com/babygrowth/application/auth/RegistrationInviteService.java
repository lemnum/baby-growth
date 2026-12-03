package com.babygrowth.application.auth;

import com.babygrowth.application.error.BizException;
import com.babygrowth.application.model.Views.RegistrationInviteView;
import com.babygrowth.application.port.AuthStore;
import com.babygrowth.application.port.RegistrationInviteStore;
import com.babygrowth.application.port.SystemConfigPort;
import java.security.SecureRandom;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 注册邀请（平台级）：生成 / 列表 / 撤销 / 兑换。
 *
 * <p><b>只管"谁能成为用户"，不管"谁能进家庭"</b>。注册成功后是一个孤儿账号，
 * 入家走 {@code InviteService}（家庭邀请）。把两件事合成一个码，会让"家庭创建者"
 * 和"平台管理员"两个权限主体混在一起，撤销时也说不清该由谁撤。
 *
 * <p>三种途径（{@code code|phone|email}）的字段、接口、页面都实现了，但
 * <b>能生成哪几种由配置 {@code registration_invite_channels} 决定</b>，默认只有 {@code code}。
 * 放开只改一行配置，不用改代码——因为 phone/email 在注册时要发短信/邮件验证，
 * 那是另一条独立审核链，不该为了"能选"就先接上。
 */
@Service
public class RegistrationInviteService {

    private static final Logger log = LoggerFactory.getLogger(RegistrationInviteService.class);

    private static final String ROLE_ADMIN = "ROLE_ADMIN";

    /**
     * 码字符集：32 个，去掉 {@code 0O1IL} 这些"念出来会错"的。
     *
     * <p>32^8 ≈ 1.1 万亿，配上"一次性 + 24 小时 + 限流"，爆破不现实。
     * 用大小写混排是刻意的：码要能口头念、也要能截图，纯数字 8 位只有 1 亿，太薄。
     */
    private static final String CODE_CHARSET = "23456789ABCDEFGHJKMNPQRSTUVWXYZ";
    private static final int CODE_LENGTH = 8;
    private static final int CODE_RETRY = 5;

    private static final String CHANNEL_CODE = "code";
    private static final String CHANNEL_PHONE = "phone";
    private static final String CHANNEL_EMAIL = "email";

    private final RegistrationInviteStore invites;
    private final AuthStore auth;
    private final SystemConfigPort config;
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();

    public RegistrationInviteService(RegistrationInviteStore invites,
                                     AuthStore auth,
                                     SystemConfigPort config,
                                     Clock clock) {
        this.invites = invites;
        this.auth = auth;
        this.config = config;
        this.clock = clock;
    }

    /**
     * 生成一条注册邀请。
     *
     * @param channel     {@code code}（不绑对象）/ {@code phone} / {@code email}
     * @param targetValue phone/email 时必填，注册时必须是这个值
     * @param ttlHours    有效期（小时），null 用配置默认
     * @param maxUses     可用次数，null 用配置默认
     */
    @Transactional
    public RegistrationInviteView create(long operatorId, String channel, String targetValue,
                                         Integer ttlHours, Integer maxUses) {
        requireAdmin(operatorId);
        String ch = normalizeChannel(channel);
        if (!allowedChannels().contains(ch)) {
            throw BizException.badRequest(1030, "该邀请方式暂未开放");
        }

        String target = normalizeTarget(ch, targetValue);
        int ttl = clamp(ttlHours == null ? intConfig("registration_invite_ttl_hours", 24) : ttlHours,
                1, 24 * 30);
        int uses = clamp(maxUses == null ? intConfig("registration_invite_max_uses", 1) : maxUses,
                1, 50);

        long now = clock.millis();
        String code = nextCode(now);
        long id = invites.create(code, ch, target, uses, now + ttl * 3_600_000L, operatorId, now);
        log.info("生成注册邀请 id={} channel={} ttl={}h maxUses={} operator={}", id, ch, ttl, uses, operatorId);
        return invites.findById(id, now)
                .orElseThrow(() -> new IllegalStateException("刚写入的邀请读不到，id=" + id));
    }

    /** 管理端列表：未删除的全部，按创建时间倒序。 */
    public List<RegistrationInviteView> list(long operatorId) {
        requireAdmin(operatorId);
        return invites.list(clock.millis(), 100);
    }

    /** 撤销。已用完/已撤销的再撤没有意义，直接报"已失效"。 */
    @Transactional
    public void revoke(long operatorId, long inviteId) {
        requireAdmin(operatorId);
        if (!invites.revoke(inviteId, clock.millis())) {
            throw BizException.conflict(5011, "邀请码已失效或已被用完");
        }
        log.info("撤销注册邀请 id={} operator={}", inviteId, operatorId);
    }

    /**
     * 注册时校验并占用一次名额。由 {@code AuthService} 在同一个事务里调用。
     *
     * <p>先查一次再 {@code consume}，是"快速失败 + CAS 兜底"：查的时候码还有效、
     * 真正占用时可能已经被另一个家人用掉了，那时 CAS 影响 0 行，整段注册回滚。
     */
    public RegistrationInviteView redeem(String code, long userId) {
        long now = clock.millis();
        RegistrationInviteView invite = invites.findByCode(code, now)
                .orElseThrow(() -> BizException.badRequest(1031, "邀请码无效"));
        if (!invite.usable()) {
            throw BizException.conflict(5011, "邀请码已被使用或已过期");
        }
        if (!invites.consume(invite.id(), userId, now)) {
            throw BizException.conflict(5011, "邀请码已被使用或已过期");
        }
        log.info("注册邀请被使用 inviteId={} channel={} userId={}", invite.id(), invite.channel(), userId);
        return invite;
    }

    // ------------------------------------------------------------------ 内部

    private void requireAdmin(long userId) {
        if (!auth.hasRole(userId, ROLE_ADMIN)) {
            throw BizException.forbidden(3007, "只有管理员可以管理注册邀请");
        }
    }

    private String normalizeChannel(String channel) {
        if (channel == null || channel.isBlank()) {
            return CHANNEL_CODE;
        }
        String ch = channel.trim().toLowerCase();
        if (!List.of(CHANNEL_CODE, CHANNEL_PHONE, CHANNEL_EMAIL).contains(ch)) {
            throw BizException.badRequest(1030, "邀请方式只能是 code / phone / email");
        }
        return ch;
    }

    /** 只有 phone/email 带绑定值；code 传了也忽略，避免"看起来绑了其实没绑"。 */
    private String normalizeTarget(String channel, String targetValue) {
        if (CHANNEL_CODE.equals(channel)) {
            return null;
        }
        String value = targetValue == null ? "" : targetValue.trim();
        if (value.isEmpty()) {
            throw BizException.badRequest(1030, "绑定手机号或邮箱时必须填写具体值");
        }
        if (CHANNEL_PHONE.equals(channel) && !value.matches("^1[3-9]\\d{9}$")) {
            throw BizException.badRequest(1030, "手机号格式不正确");
        }
        if (CHANNEL_EMAIL.equals(channel)
                && !value.matches("^[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}$")) {
            throw BizException.badRequest(1030, "邮箱格式不正确");
        }
        return value;
    }

    private List<String> allowedChannels() {
        String raw = config.value("registration_invite_channels");
        if (raw == null || raw.isBlank()) {
            return List.of(CHANNEL_CODE);
        }
        List<String> list = new ArrayList<>();
        for (String part : raw.split(",")) {
            String ch = part.trim().toLowerCase();
            if (!ch.isEmpty()) {
                list.add(ch);
            }
        }
        return list.isEmpty() ? List.of(CHANNEL_CODE) : list;
    }

    private String nextCode(long now) {
        for (int i = 0; i < CODE_RETRY; i++) {
            String candidate = randomCode();
            if (invites.findByCode(candidate, now).isEmpty()) {
                return candidate;
            }
        }
        throw new IllegalStateException("生成邀请码连续撞库 " + CODE_RETRY + " 次，检查码空间");
    }

    private String randomCode() {
        StringBuilder sb = new StringBuilder(CODE_LENGTH);
        for (int i = 0; i < CODE_LENGTH; i++) {
            sb.append(CODE_CHARSET.charAt(random.nextInt(CODE_CHARSET.length())));
        }
        return sb.toString();
    }

    private int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private int intConfig(String key, int fallback) {
        String raw = config.value(key);
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException ex) {
            log.warn("配置 {} 不是整数：{}，使用默认值 {}", key, raw, fallback);
            return fallback;
        }
    }
}
