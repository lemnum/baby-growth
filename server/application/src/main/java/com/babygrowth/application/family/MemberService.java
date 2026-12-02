package com.babygrowth.application.family;

import com.babygrowth.application.error.BizException;
import com.babygrowth.application.model.Views.MemberItem;
import com.babygrowth.application.model.Views.MemberRelation;
import com.babygrowth.application.model.Views.MemberRow;
import com.babygrowth.application.model.Views.MemberView;
import com.babygrowth.application.model.Views.SwitchView;
import com.babygrowth.application.port.FamilyStore;
import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 家庭成员与家庭开关。
 *
 * <p>三条规则决定了这里的写法：
 * <ol>
 *   <li><b>成员只能是"离开"，不能是"删除"</b>。{@code status} 改成 removed/left，行留着——
 *       被移除者的日记要还在（他写的内容不会因为被踢出家庭就消失），成员历史也要能追溯。</li>
 *   <li><b>创建者没有退出路径</b>。他要么转让、要么删除家庭（02 §4 S10）。
 *       所以"移除自己"和"退出家庭"对 owner 都是 3010，而不是一个能点但会失败的按钮。</li>
 *   <li><b>冷静期只锁写操作，不锁退出</b>。退出是账号权利，不该被家庭状态锁住 7 天（02 §6）。
 *       所以 {@link #leave} 的 {@code requireMember} 传的是 {@code writable=false}。</li>
 * </ol>
 */
@Service
public class MemberService {

    private static final Logger log = LoggerFactory.getLogger(MemberService.class);

    private final FamilyStore families;
    private final FamilyService familyService;
    private final Clock clock;

    public MemberService(FamilyStore families, FamilyService familyService, Clock clock) {
        this.families = families;
        this.familyService = familyService;
        this.clock = clock;
    }

    /**
     * 成员列表。
     *
     * <p>读操作不要求家庭 {@code writable}：冷静期内的家庭也要能让成员看到"还有谁在这个家"，
     * 否则用户只能看到一条"已申请删除"的横幅，连去找谁商量都做不到。
     */
    public List<MemberItem> members(long userId, long familyId) {
        MemberView me = familyService.requireMember(familyId, userId, false);
        List<MemberRow> rows = families.listMembers(familyId);
        if (rows.isEmpty()) {
            return List.of();
        }

        Map<Long, List<MemberRelation>> byMember = new LinkedHashMap<>();
        for (MemberRelation relation : families.listRelations(rows.stream().map(MemberRow::memberId).toList())) {
            byMember.computeIfAbsent(relation.memberId(), key -> new ArrayList<>()).add(relation);
        }

        return rows.stream()
                .map(row -> new MemberItem(
                        row.memberId(),
                        row.userId(),
                        row.username(),
                        row.nickname(),
                        row.role(),
                        row.joinedAt(),
                        row.userId() == userId,
                        // 服务端算好"能不能移除"：创建者不能移除自己，也不该给"移除创建者"留按钮位置
                        me.owner() && !"owner".equals(row.role()) && row.userId() != userId,
                        List.copyOf(byMember.getOrDefault(row.memberId(), List.of()))))
                .toList();
    }

    /**
     * 移除成员（创建者）。
     *
     * <p>CAS 失败返回 409 而不是静默成功：两个端同时点"移除"时，第二次必须让调用方知道
     * "你要移的人已经不在了"，否则两个人都以为自己删掉了。
     */
    @Transactional
    public void removeMember(long userId, long familyId, long memberId) {
        MemberView me = familyService.requireMember(familyId, userId, true);
        if (!me.owner()) {
            throw BizException.forbidden(3007, "只有家庭创建者可以移除成员");
        }

        MemberRow target = families.listMembers(familyId).stream()
                .filter(row -> row.memberId() == memberId)
                .findFirst()
                .orElseThrow(() -> BizException.notFound(4008, "成员不存在或已离开该家庭"));
        if ("owner".equals(target.role())) {
            throw BizException.forbidden(3010, "不能移除家庭创建者，请先转让或删除家庭");
        }

        long now = clock.millis();
        if (!families.markMemberLeft(familyId, memberId, "removed", "kicked", now)) {
            throw BizException.conflict(5006, "该成员已不在这个家庭里");
        }
        families.recountMembers(familyId, now);
        log.info("成员被移除 familyId={} memberId={} userId={} by={}",
                familyId, memberId, target.userId(), userId);
    }

    /**
     * 主动退出。
     *
     * <p>{@code writable=false} 是有意的：家庭进入冷静期后写操作全禁，但退出是账号权利
     * （02 §6"唯一例外"）。锁住它等于把一个想离开的人按在只读页面里 7 天。
     */
    @Transactional
    public void leave(long userId, long familyId) {
        MemberView me = familyService.requireMember(familyId, userId, false);
        if (me.owner()) {
            throw BizException.forbidden(3010, "家庭创建者不能退出，请先转让或删除家庭");
        }

        long now = clock.millis();
        if (!families.markMemberLeft(familyId, me.id(), "left", "left", now)) {
            throw BizException.conflict(5006, "你已经不在这个家庭里了");
        }
        families.recountMembers(familyId, now);
        log.info("成员主动退出 familyId={} userId={}", familyId, userId);
    }

    /** 开关读取：任何成员都能看（前端要据此决定按钮渲染），冷静期也能看。 */
    public List<SwitchView> switches(long userId, long familyId) {
        familyService.requireMember(familyId, userId, false);
        return ordered(families.listSwitches(familyId));
    }

    /**
     * 开关整包更新（创建者）。
     *
     * <p>整包而不是单项：一次请求把 5 项都带上，避免"改了一半"的中间态——
     * 前端的开关页本来就是一屏 5 个，逐项提交只会多 4 次往返和 4 种失败组合。
     *
     * <p>只接受 {@link FamilyService#SWITCHABLE_PERMS} 里的项：传了别的 perm_code 直接 400，
     * 而不是静默忽略——静默忽略会让前端以为"改了但没生效"是后端 bug。
     */
    @Transactional
    public List<SwitchView> updateSwitches(long userId, long familyId, List<SwitchView> updates) {
        MemberView me = familyService.requireMember(familyId, userId, true);
        if (!me.owner()) {
            throw BizException.forbidden(3007, "只有家庭创建者可以修改开关");
        }
        if (updates == null || updates.isEmpty()) {
            throw BizException.badRequest(1020, "请至少提交一项开关");
        }

        long now = clock.millis();
        for (SwitchView update : updates) {
            if (update.permCode() == null || !FamilyService.SWITCHABLE_PERMS.contains(update.permCode())) {
                throw BizException.badRequest(1020, "不支持修改该权限项：" + update.permCode());
            }
            if (!families.updateSwitch(familyId, update.permCode(),
                    update.allowParent(), update.allowKid(), userId, now)) {
                // 5 行是建家庭时插满的，缺行意味着数据被外力删过——宁可报错也不悄悄补行
                throw new BizException(500, 9000, "家庭开关数据异常，请联系管理员");
            }
        }
        log.info("开关更新 familyId={} by={} items={}", familyId, userId, updates.size());
        return ordered(families.listSwitches(familyId));
    }

    /** 按 {@code SWITCHABLE_PERMS} 的顺序输出：前端整包渲染，顺序不能随查询变化。 */
    private List<SwitchView> ordered(List<SwitchView> rows) {
        Map<String, SwitchView> byCode = new LinkedHashMap<>();
        for (SwitchView row : rows) {
            byCode.put(row.permCode(), row);
        }
        List<SwitchView> result = new ArrayList<>(FamilyService.SWITCHABLE_PERMS.size());
        for (String perm : FamilyService.SWITCHABLE_PERMS) {
            SwitchView row = byCode.get(perm);
            if (row != null) {
                result.add(row);
            }
        }
        return List.copyOf(result);
    }
}
