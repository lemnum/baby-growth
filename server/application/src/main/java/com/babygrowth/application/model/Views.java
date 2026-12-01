package com.babygrowth.application.model;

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

    /** 时间轴卡片：只带列表需要的列，正文/图片详情留给详情页。 */
    public record DiaryCard(long id, String title, String textContent, int imageCount,
                            int likeCount, int commentCount, long postTime) {
    }

    /** 家庭开关的一行。 */
    public record SwitchView(String permCode, boolean allowParent, boolean allowKid) {
    }
}
