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

    /**
     * 时间轴卡片：只带列表需要的列，正文/图片详情留给详情页。
     *
     * <p>{@code coverUrl} 是第 0 张图的地址（没有图就是 null）：列表页要缩略图，
     * 让前端为每条记录再打一次详情接口等于把 10 条变成 11 次往返。
     * 宽高不在这里给——缩略图是定尺寸裁切，只有详情页的大图才需要真实比例。
     */
    public record DiaryCard(long id, String title, String textContent, int imageCount,
                            int likeCount, int commentCount, long postTime, String coverUrl) {
    }

    /**
     * 一张已绑定到日记的图片。
     *
     * <p>{@code url} 是<b>站内相对路径</b>（{@code /files/2026/12/xxx.jpg}），客户端自己拼基地址——
     * 服务端不知道客户端从哪个域名/内网地址访问，写死绝对地址必然有一端是错的。
     */
    public record ImageRef(long fileId, String url, int width, int height, int sortNo) {
    }

    /**
     * {@code file_asset} 的一行。{@code bizId} 为空表示"还没被任何业务认领"（孤儿文件）。
     *
     * <p>{@code path} 是磁盘相对路径，{@code url} 是给客户端的站内路径：两者刻意分开，
     * 因为换存储时路径会变、URL 不变。
     */
    public record FileAssetView(long id, String path, String url, String mime, long size,
                                int width, int height, Long familyId, Long bizId, String status) {
    }

    /**
     * 待清理的孤儿文件：只带清理任务需要的两列。
     *
     * <p>为什么不复用 {@link FileAssetView}：清理任务每小时扫一批，扫的是全表最老的那些行，
     * 带上 url/mime/宽高只是白读几列。而且这里一旦要得更多，就说明清理逻辑正在膨胀。
     */
    public record OrphanAsset(long id, String path) {
    }

    /**
     * 日记的一整行（含宝宝名与作者名，一次 join 查全）。
     *
     * <p>查询条件已经带了可见性（{@code audit_status='pass' OR 作者本人}）与
     * {@code deleted_seq=0}，所以**查得到就等于"这个人能看"**，用例层不用再判一次。
     * 权限（能不能改/删）另外算，见 {@link #of}。
     */
    public record DiaryRow(long id, long familyId, long childId, String childName,
                           long authorUserId, String authorName,
                           String title, String textContent, int imageCount,
                           int likeCount, int commentCount, long postTime, long createdAt,
                           String status, String auditStatus, String auditRejectReason,
                           int editCount) {
    }

    /**
     * 详情接口的响应：{@link DiaryRow} 加上与"看的人"相关的三个派生字段。
     *
     * <p>{@code canEdit} / {@code canDelete} 由服务端算，前端不重复实现权限规则——
     * 与「我的家庭」里的 {@code writable} 同一个理由：规则只写一处。
     */
    public record DiaryView(long id, long familyId, long childId, String childName,
                            long authorUserId, String authorName, boolean mine,
                            String title, String textContent, int imageCount,
                            int likeCount, int commentCount, long postTime, long createdAt,
                            String status, String auditStatus, String auditRejectReason,
                            int editCount, boolean canEdit, boolean canDelete,
                            List<ImageRef> images) {

        public static DiaryView of(DiaryRow row, long viewerUserId, boolean canEdit, boolean canDelete,
                                   List<ImageRef> images) {
            return new DiaryView(row.id(), row.familyId(), row.childId(), row.childName(),
                    row.authorUserId(), row.authorName(), row.authorUserId() == viewerUserId,
                    row.title(), row.textContent(), row.imageCount(), row.likeCount(),
                    row.commentCount(), row.postTime(), row.createdAt(), row.status(),
                    row.auditStatus(), row.auditRejectReason(), row.editCount(),
                    canEdit, canDelete, images);
        }
    }

    /** 家庭开关的一行。 */
    public record SwitchView(String permCode, boolean allowParent, boolean allowKid) {
    }
}
