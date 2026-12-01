package com.babygrowth.application.model;

import java.util.List;

/**
 * 用例层读模型。全部用 record：查询结果只读，不需要 setter，也不让持久化实体泄漏到这一层。
 *
 * <p>放在一个文件里是为了避免十几个 3 行文件散落——它们共享同一个角色：
 * "数据库里查出来的那行数据的只读投影"。
 */
public final class Views {

    private Views() {
    }

    /** 账户主体（不含凭证）。 */
    public record UserView(long id, String username, String nickname, String status) {

        public boolean active() {
            return "active".equals(status);
        }

        public boolean pending() {
            return "pending".equals(status);
        }

        public boolean disabled() {
            return "disabled".equals(status);
        }
    }

    /** 一条登录凭证。 */
    public record IdentityView(long id, long userId, String provider, String identifier, boolean allowLogin) {
    }

    /** 登录票据：把"这次是哪个微信"从静默登录带到短信登录。 */
    public record LoginTicket(long id, String appid, String openid, String unionid,
                              String stage, Long userId, long expireAt) {
    }

    /** 待校验的验证码行（只给哈希，明文不落库也不出库）。 */
    public record SmsCodeView(long id, String codeHash, long expireAt, int verifyFailCount) {
    }

    /** 家庭成员 + 家庭状态：一次查全，避免"查成员再查家庭"两次往返。 */
    public record MemberView(long id, long familyId, long userId, String role, String familyStatus) {

        public boolean owner() {
            return "owner".equals(role);
        }

        public boolean active() {
            return "active".equals(familyStatus);
        }
    }

    /** 宝宝档案。 */
    public record ChildView(long id, long familyId, String name, String birthday) {
    }

    /** 宝宝列表项：列表页要展示性别与排序，比 {@link ChildView} 多两个字段。 */
    public record ChildBrief(long id, long familyId, String name, String gender,
                             String birthday, int birthOrder) {
    }

    /**
     * 「我的家庭」列表里的一行。
     *
     * <p>{@code memberCount} 由子查询实时数，不读 {@code family.member_count}：
     * 那个字段靠写路径维护，本期没有加入/退出接口，很容易变成陈旧值。
     */
    public record MyFamilyView(long familyId, String name, String role, String status,
                               int memberCount, int maxMembers, long createdAt) {
    }

    /**
     * 家庭 + 该家庭的宝宝列表。
     *
     * <p>{@code writable} 是 {@code status == 'active'} 的派生值：前端不该硬编码状态字符串，
     * 但也要能区分"只读的家庭"（frozen，冷静期）——07 §2.2 要求冻结家庭仍在列表里可见。
     */
    public record FamilySummary(long familyId, String name, String role, String status,
                                boolean writable, int memberCount, int maxMembers,
                                List<ChildBrief> children) {
    }

    /** 「我的家庭」整包：列表 + 配额，前端据此决定「+ 创建家庭」是否置灰。 */
    public record MyFamiliesView(List<FamilySummary> families, int quotaLimit, int quotaUsed) {
    }

    /** 时间轴卡片：只带列表需要的列，正文/图片详情留给详情页。 */
    public record DiaryCard(long id, String title, String textContent, int imageCount,
                            int likeCount, int commentCount, long postTime) {
    }

    /** 家庭开关的一行。 */
    public record SwitchView(String permCode, boolean allowParent, boolean allowKid) {
    }
}
