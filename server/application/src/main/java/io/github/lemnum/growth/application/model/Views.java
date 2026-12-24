package io.github.lemnum.growth.application.model;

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

    /**
     * 一行资产在磁盘上挂着的全部文件：缩略图 → 预览图 → 原图。
     *
     * <p>顺序是刻意的：<b>先删副本，最后删原图</b>。清理任务是先 CAS 改状态再删盘，
     * 万一删到一半进程被杀，行已经在 recycled/purged 上；原图留到最后，至少"真相"还在，
     * 而副本本来就只是可重建的衍生物。
     *
     * <p>空值一律跳过：老数据的副本列是 NULL，生成失败时也是 NULL。
     */
    static List<String> diskPaths(String path, String previewPath, String thumbPath) {
        List<String> out = new java.util.ArrayList<>(3);
        if (thumbPath != null) {
            out.add(thumbPath);
        }
        if (previewPath != null) {
            out.add(previewPath);
        }
        if (path != null) {
            out.add(path);
        }
        return out;
    }

    /**
     * 账户主体（不含凭证）。
     *
     * <p>{@code tokenVersion} 是登录闸门的比对值（见 {@code AuthService#requireActive}）：
     * token 里签着签发时的版本号，与库里这一列不一致就说明"这张 token 是换绑之前签的"。
     * 它只用于服务端比对，<b>绝不出现在任何对外视图里</b>——泄漏出去等于告诉攻击者
     * 什么时候该重放。
     */
    public record UserView(long id, String username, String nickname, String status, int tokenVersion) {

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

    /**
     * 密码凭证（{@code provider='password'} 那一行）。
     *
     * <p><b>为什么 identifier 存的是 userId 而不是用户名</b>：密码属于账号，不属于用户名。
     * 用户名允许改一次，如果密码行挂在用户名下，改名就得同时改两处，漏一处就是"改名后密码失效"。
     * 挂在 userId 下，改名与密码彻底解耦。
     *
     * <p>{@code credential} 是哈希串，只在校验时读，绝不出现在任何视图里。
     *
     * <p>{@code tokenVersion} 是从 {@code sys_user} join 出来的，不是凭证自己的列：
     * 密码登录是"新开一次会话"，签 token 时要带当前版本号，顺手查出来省一次往返。
     */
    public record PasswordCredential(long userId, String credential, boolean allowLogin, String status,
                                     int tokenVersion) {
    }

    /**
     * 当前登录用户的自助资料（「我的」页）。
     *
     * <p>{@code usernameChangeable} 是派生值而不是状态值：规则是"只能改一次"，
     * 由 {@code username_change_count < 1} 算出来。前端不该自己拿 count 去比阈值——
     * 阈值一改就要改两个端。
     *
     * <p>{@code username} 必须出现在这里：家庭邀请按用户名定向，而用户名是注册时自动生成的
     * （{@code user_} + 8 位数字）。不显示出来，用户既不知道自己的用户名，也没法念给家人。
     *
     * <p>{@code hasPassword} / {@code wechatBound} 同样是派生值，而且是一对"逃生通道"指示：
     * 微信注册的用户没有密码，密码注册的用户没绑微信。<b>两个都为 false 意味着这个账号
     * 只能靠当前这台设备的登录态进来</b>，换设备就再也进不去了——前端必须提示他去补一个。
     *
     * <p>{@code isAdmin} / {@code canModerate} 是"要不要渲染某个入口"的唯一依据。只给能力位、
     * 不给角色码全集：前端只用得到"能不能做"，把 RBAC 词表下发给它等于把权限模型也变成前端契约，
     * 以后加一个角色要改两个端。三个判定（{@code has_password} 与这两个）在同一次查询里算完，
     * 不额外往返。
     *
     * <p>能力位与库里的关系是"派生"，不是"复制"：
     * <ul>
     *   <li>{@code isAdmin} = {@code sys_role.is_super = 1}（唯一超管标识，不是 {@code is_system}）；</li>
     *   <li>{@code canModerate} = 超管，或拥有 {@code diary.audit.manual} 权限点。
     *       与服务端 {@code accessPolicy.require(userId, "diary.audit.manual")} 同口径，
     *       所以管理员天然看到审核入口，审核员也看得到。</li>
     * </ul>
     * <b>能力位只用来渲染，永远不是判定依据</b>：前端缓存可以被篡改，
     * 真正拦人的是每个接口上的 {@code AccessPolicy.require}。
     */
    public record MeView(long id, String username, String nickname, String status,
                         String registerSource, long registeredAt,
                         int usernameChangeCount, boolean usernameChangeable,
                         boolean hasPassword, boolean wechatBound,
                         boolean isAdmin, boolean canModerate) {
    }

    /**
     * 换绑微信的回执：最新资料 + <b>新 token</b>。
     *
     * <p>为什么必须回一张新 token：换绑会 {@code token_version + 1}，把旧微信上的会话立刻踢掉，
     * 但<b>正在换绑的这台设备</b>用的也是旧版本 token——不回新的，换绑成功的那一刻
     * 当前用户自己先被踢下线，表现是"换绑后点什么都提示登录已失效"。
     *
     * <p>不复用 {@link MeView} 直接加一个 token 字段，是因为 {@code GET /api/me} 也返回它：
     * 让"读资料"顺便带一张凭证出去，等于每读一次都在续期。
     */
    public record RebindView(MeView me, String token) {
    }

    /**
     * 一条注册邀请（平台级）。
     *
     * <p>{@code expired} 与 {@code usable} 都是查询时算的派生值：过期不改库（改库要靠定时任务，
     * 会有延迟窗口，窗口里码还能用），判定一律用 {@code expire_at > now}。
     *
     * <p>{@code targetValue} 在 {@code channel=code} 时为 null——"不绑对象"正是它的语义：
     * 谁拿到码谁用。
     */
    public record RegistrationInviteView(long id, String code, String channel, String targetValue,
                                         int maxUses, int usedCount, String status,
                                         long expireAt, long createdAt, long createdBy, String creatorName,
                                         boolean expired, boolean usable) {
    }

    /** 登录票据：把"这次是哪个微信"从静默登录带到短信登录。 */
    public record LoginTicket(long id, String appid, String openid, String unionid,
                              String stage, Long userId, long expireAt) {
    }

    /** 待校验的验证码行（只给哈希，明文不落库也不出库）。 */
    public record SmsCodeView(long id, String codeHash, long expireAt, int verifyFailCount) {
    }

    /**
     * 家庭能力集：前端把按钮<b>置灰</b>的唯一依据（docs/12 §2.4）。
     *
     * <p>为什么不把 {@code role} 发给前端让它自己判：那等于在前端复制一份权限矩阵，
     * 两次改动就会漂移成"按钮亮着、点了 403"。这里给的是<b>算好的结果</b>，
     * 前端只做 "true 就画、false 就灰" 这一件事。
     *
     * <p>拆成两个 {@code canDeleteOwn*} 而不是文档里的一个 {@code canDeleteOwn}：
     * "删自己的日记"与"删自己的评论"是两个权限点，合成一个布尔之后，
     * 用户在配置页只关掉其中一个，前端就分不清该灰哪一颗按钮了。
     */
    public record FamilyCapabilities(boolean canEditChild, boolean canEditGrowth,
                                     boolean canEditVaccine,
                                     boolean canPost, boolean canComment, boolean canLike,
                                     boolean canDeleteOwnDiary, boolean canDeleteOwnComment) {

        /** 全开：创建者恒有全部权限，不进配置表。 */
        public static FamilyCapabilities all() {
            return new FamilyCapabilities(true, true, true, true, true, true, true, true);
        }

        /** 全关：只用于"这个家庭查不到"的降级，宁可灰着也不能点亮一个必定 403 的按钮。 */
        public static FamilyCapabilities none() {
            return new FamilyCapabilities(false, false, false, false, false, false, false, false);
        }
    }

    /** 一次取一组家庭的角色权限行：列表页要一次算完所有家庭的能力集，不能每家一次往返。 */
    public record FamilyRolePermissionRow(long familyId, String roleCode, String permCode, boolean allow) {
    }

    /** 家庭成员 + 家庭状态：一次查全，避免"查成员再查家庭"两次往返。 */
    public record MemberView(long id, long familyId, long userId, String role, boolean isOwner, String familyStatus) {

        public boolean owner() {
            return isOwner;
        }

        public boolean active() {
            return "active".equals(familyStatus);
        }
    }

    /** 宝宝档案。 */
    public record ChildView(long id, long familyId, String name, String birthday) {
    }

    /**
     * 宝宝列表项：首页切换、档案列表、家庭概览共用。
     *
     * <p>{@code sortOrder} 是展示顺序（可拖动），{@code birthOrder} 是"第几个宝宝"的稳定标识，
     * 两者刻意分开：拖顺序不该改写出生次序，改名也不该让宝宝在列表里跳位。
     *
     * <p>{@code avatarUrl} / {@code backgroundUrl} 是站内相对路径，图已失效时为 null，
     * 前端据此画首字母占位与默认底图。
     *
     * <p>{@code pendingDelete}=true 时这条档案仍在家里的宝宝列表中（全家可读），
     * 但已进入 7 天删除倒计时：前端给头像加灰罩、名字后面标「删除中」，且不能拖动排序。
     * {@code purgeAt} 是到期时间戳，前端可以显示"还有几天"。
     */
    public record ChildBrief(long id, long familyId, String name, String gender,
                             String birthday, int birthOrder, int sortOrder,
                             Long avatarFileId, Long backgroundFileId,
                             String avatarUrl, String backgroundUrl,
                             double avatarFocusX, double avatarFocusY, double avatarZoom,
                             double backgroundFocusX, double backgroundFocusY, double backgroundZoom,
                             boolean pendingDelete, Long purgeAt) {
    }

    /**
     * 「我的家庭」列表里的一行。
     *
     * <p>{@code memberCount} 由子查询实时数，不读 {@code family.member_count}：
     * 那个字段靠写路径维护，本期没有加入/退出接口，很容易变成陈旧值。
     *
     * <p>{@code coverUrl} 是<b>站内相对路径</b>，前端自己拼基地址（同 {@link ImageRef#url}）。
     * 封面文件可能已被删（日记进了回收站又被清理），所以这一列 LEFT JOIN 后仍可能为空：
     * 空表示"这个家庭没有可用的封面"，不是"没设过"——两者对前端都是画默认底图。
     */
    public record MyFamilyView(long familyId, String name, String coverUrl, String role, boolean isOwner,
                               String status, int memberCount, int maxMembers, long createdAt) {
    }

    /**
     * 家庭 + 该家庭的宝宝列表。
     *
     * <p>{@code writable} 是 {@code status == 'active'} 的派生值：前端不该硬编码状态字符串，
     * 但也要能区分"只读的家庭"（frozen，冷静期）——07 §2.2 要求冻结家庭仍在列表里可见。
     */
    public record FamilySummary(long familyId, String name, String coverUrl, String role, boolean isOwner,
                                String status, boolean writable, int memberCount, int maxMembers,
                                FamilyCapabilities capabilities, List<ChildBrief> children) {
    }

    /**
     * 单个家庭的资料（改名/换封面页的回填数据）。
     *
     * <p>{@code coverFileId} 与 {@code coverUrl} 一起给：前者用来在"从相册选封面"里
     * 高亮当前那张，后者用来渲染。只给 URL 的话，前端要从 URL 反解 fileId——那是把
     * 存储路径当协议用，换存储就得跟着改。
     *
     * <p>{@code canEdit} 由服务端算（创建者 且 家庭未冻结）：规则写两处，
     * 迟早与后端漂移成"输入框能打字、点了 403"。
     */
    public record FamilyProfile(long familyId, String name, Long coverFileId, String coverUrl,
                                String status, boolean canEdit) {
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
     *
     * <p>{@code manualAuditStatus} 必须与 {@code auditStatus} 一起返回：人工审核是压在机器
     * 结论之上的一层，人工通过后机器那句 reject 不改写（见 ModerationService.decide）。
     * 只给机器状态会让列表出现"内容已经能看了、角标还写着未通过"的自相矛盾——
     * 可见性 SQL 早就认了人工通过，卡片状态也必须认。前端按"人工优先"渲染角标。
     */
    public record DiaryCard(long id, String title, String textContent, int imageCount,
                            int likeCount, int commentCount, long postTime, String coverUrl,
                            String secondCoverUrl,
                            String auditStatus, String manualAuditStatus,
                            boolean likedByMe, String likerLabels, String myRelation,
                            String childNames) {
    }

    /**
     * 一条日记关联的宝宝（V26 多宝宝关联）：详情页「写给 A、B」与编辑态回填关联用。
     *
     * <p>按主归属优先、再按家庭宝宝顺序返回；{@code primary} 对应 {@code diary.child_id}。
     */
    public record DiaryChildRef(long id, String name, String birthday, boolean primary) {
    }

    /**
     * 归档日历里的一天：本地日期 + 这一天的记录条数。
     *
     * <p>只回"有记录的日子"，没有记录的日期不出现——空日期在日历/jump 弹层上点进去就是白屏。
     * 条数由服务端算，前端不要数已加载的条目（数出来的数一定偏小，同相册月份索引那条规则）。
     *
     * <p>刻意不返回 {@code month}：月与年由前端按 {@code date} 前缀分组成
     * {@code yyyy-MM} / {@code yyyy}，少一个字段就少一处"月和日对不上"的可能。
     * {@code date} 是 {@code yyyy-MM-dd} 的<b>本地日</b>，时区口径与相册的 {@code month} 同一个
     * （{@code app.album.tz-offset-minutes}）。
     */
    public record DiaryCalendarDay(String date, int count) {
    }

    /**
     * 一张已绑定到日记的图片。
     *
     * <p>{@code url} 是<b>站内相对路径</b>（{@code /files/2026/12/xxx.jpg}），客户端自己拼基地址——
     * 服务端不知道客户端从哪个域名/内网地址访问，写死绝对地址必然有一端是错的。
     *
     * <p>{@code auditStatus}/{@code auditReason} 是<b>这张图</b>的审核结论：结论挂在
     * {@code file_asset} 上，编辑时换个绑不重审。
     *
     * <p>{@code previewUrl}/{@code thumbUrl} 的<b>回退在 SQL 里做完</b>（缺档就用下一档顶，
     * 最终一定等于原图），前端直接渲染，不用每处写 {@code thumb || preview || url}——
     * 那种写法漏一处，那一处就会在这张图没有副本时白屏。
     */
    public record ImageRef(long fileId, String url, String previewUrl, String thumbUrl,
                           int width, int height, int sortNo,
                           String auditStatus, String auditReason) {
    }

    /**
     * {@code file_asset} 的一行。{@code bizId} 为空表示"还没被任何业务认领"（孤儿文件）。
     *
     * <p>{@code path} 是磁盘相对路径，{@code url} 是给客户端的站内路径：两者刻意分开，
     * 因为换存储时路径会变、URL 不变。
     *
     * <p>两档展示副本可空（还没生成 / 生成失败）。审核只读 {@code path}（原图），
     * 副本是服务端从原图转出来的，内容同源。
     */
    public record FileAssetView(long id, String path, String url, String mime, long size,
                                int width, int height, Long familyId, Long bizId, String status,
                                String previewPath, String previewUrl,
                                String thumbPath, String thumbUrl) {
    }

    /**
     * 待清理的孤儿文件：只带清理任务需要的路径，含两档展示副本（可空）。
     *
     * <p>为什么不复用 {@link FileAssetView}：清理任务每小时扫一批，扫的是全表最老的那些行，
     * 带上 url/mime/宽高只是白读几列。副本路径必须带——只删原图会留下两份永远没人引用、
     * 也不会被后续清理选中的文件（路径只挂在这一行上）。
     */
    public record OrphanAsset(long id, String path, String previewPath, String thumbPath) {

        /** 这一行挂着的全部物理文件，按"先删副本再删原件"的顺序。 */
        public List<String> allPaths() {
            return diskPaths(path, previewPath, thumbPath);
        }
    }

    /**
     * 日记的一整行（含宝宝名与作者名，一次 join 查全）。
     *
     * <p>查询条件已经带了可见性（{@code audit_status='pass' OR 作者本人}）与
     * {@code deleted_seq=0}，所以**查得到就等于"这个人能看"**，用例层不用再判一次。
     * 权限（能不能改/删）另外算，见 {@link #of}。
     */
    /**
     * 日记地点（V24）。{@code address} / 经纬度可为 null，但应用层写入时保证：
     * 有地点就至少有 {@code name}，且经纬度成对出现。
     */
    public record DiaryLocation(String name, String address, Double latitude, Double longitude) {
    }

    public record DiaryRow(long id, long familyId, long childId, String childName,
                           String childBirthday,
                           long authorUserId, String authorName, String authorRelation,
                           String title, String textContent, int imageCount,
                           int likeCount, int commentCount, long postTime, long createdAt,
                           String status, String auditStatus, String auditRejectReason,
                           String manualAuditStatus, String manualAuditReason,
                           String titleAuditStatus, String titleAuditReason,
                           String textAuditStatus, String textAuditReason,
                           int editCount,
                           String locationName, String locationAddress,
                           Double locationLat, Double locationLng) {
    }

    /**
     * 详情接口的响应：{@link DiaryRow} 加上与"看的人"相关的派生字段。
     *
     * <p>{@code canEdit} / {@code canDelete} / {@code canLike} / {@code canComment} 都由服务端算，
     * 前端不重复实现权限规则——与「我的家庭」里的 {@code writable} 同一个理由：规则只写一处。
     *
     * <p>{@code likedByMe} 单独拎出来而不是让前端拿点赞人列表自己找：详情页要立刻画出
     * 红心还是空心，再打一次点赞人列表既慢又会在"我刚点完"的瞬间读到旧值。
     *
     * <p>{@code authorRelation} 是作者<b>对这个宝宝的称谓</b>（爸爸 / 妈妈 / 外婆），
     * 不是权限档位：详情页右上角要回答"这是谁写的"。没有称谓时为 {@code null}，
     * 前端才回落到昵称或"家人"——写死在服务端会让前端分不清"没设"与"设了但为空"。
     */
    public record DiaryView(long id, long familyId, long childId, String childName,
                            String childBirthday,
                            long authorUserId, String authorName, String authorRelation, boolean mine,
                            String title, String textContent, int imageCount,
                            int likeCount, int commentCount, long postTime, long createdAt,
                            String status, String auditStatus, String auditRejectReason,
                            String manualAuditStatus, String manualAuditReason,
                            String titleAuditStatus, String titleAuditReason,
                            String textAuditStatus, String textAuditReason,
                            int editCount, boolean canEdit, boolean canDelete,
                            boolean likedByMe, boolean canLike, boolean canComment,
                            List<ImageRef> images, DiaryLocation location,
                            List<DiaryChildRef> children) {

        public static DiaryView of(DiaryRow row, long viewerUserId, boolean canEdit, boolean canDelete,
                                   boolean likedByMe, boolean canLike, boolean canComment,
                                   List<ImageRef> images, List<DiaryChildRef> children) {
            return new DiaryView(row.id(), row.familyId(), row.childId(), row.childName(),
                    row.childBirthday(),
                    row.authorUserId(), row.authorName(), row.authorRelation(),
                    row.authorUserId() == viewerUserId,
                    row.title(), row.textContent(), row.imageCount(), row.likeCount(),
                    row.commentCount(), row.postTime(), row.createdAt(), row.status(),
                    row.auditStatus(), row.auditRejectReason(),
                    row.manualAuditStatus(), row.manualAuditReason(),
                    row.titleAuditStatus(), row.titleAuditReason(),
                    row.textAuditStatus(), row.textAuditReason(),
                    row.editCount(),
                    canEdit, canDelete, likedByMe, canLike, canComment, images,
                    toLocation(row), children);
        }

        /** 四列全空 = 没标地点，响应里给 null 而不是一个空壳对象。 */
        private static DiaryLocation toLocation(DiaryRow row) {
            if (row.locationName() == null && row.locationAddress() == null
                    && row.locationLat() == null && row.locationLng() == null) {
                return null;
            }
            return new DiaryLocation(row.locationName(), row.locationAddress(),
                    row.locationLat(), row.locationLng());
        }
    }

    /**
     * 审核工作台的一条待审日记。
     *
     * <p>跨家庭读模型：审核员不是家庭成员，所以这里不能复用 {@link DiaryView}
     * （那个形状带着 {@code canEdit}/{@code likedByMe} 这类"看的人是我"的语义，
     * 对审核员毫无意义）。家庭名与宝宝名冗余进来，是因为列表要直接显示"哪一家的"，
     * 让前端再逐个查家庭会变成 N+1。
     *
     * <p>{@code machineReason} / {@code rejectedImageSortNos} 是给审核员的<b>判断线索</b>，
     * 不是结论：机器说"第 3 张图像色情 0.82"，人看完可能一眼判定是洗澡照。
     * 这两项也是 {@code machineStatus} 的解释，缺了它们审核员得自己找是哪张图。
     *
     * <p>{@code manualAuditStatus} 不在这个形状里：进队列的行一定是 {@code none}
     * （SQL 条件保证），把常量发给前端只会让人以为它有别的取值。
     */
    public record ModerationItem(long diaryId, long familyId, String familyName,
                                 long childId, String childName,
                                 long authorUserId, String authorName, long postTime,
                                 String title, String textContent, int imageCount, String coverUrl,
                                 String machineStatus, String machineReason,
                                 String titleAuditStatus, String textAuditStatus,
                                 List<Integer> rejectedImageSortNos,
                                 long createdAt, int editCount) {
    }

    /** 待审列表：游标分页 + 页头要用的总数。 */
    public record ModerationPage(List<ModerationItem> items, boolean hasMore, long total) {
    }

    /**
     * 待审详情：列表那条 + 全部图片。
     *
     * <p>图片用 {@link ImageRef}（与日记详情同一个形状），前端预览大图的代码可以照抄；
     * 每张图自带 {@code auditStatus}，审核员能看出"机器到底判了哪一张"。
     */
    public record ModerationDetail(ModerationItem item, List<ImageRef> images) {
    }

    /** 决策回执。{@code manualAuditBy} 用包装类型：回执要能表达"没写进去"，虽然当前总是有人。 */
    public record ModerationDecision(long diaryId, String manualAuditStatus,
                                     Long manualAuditBy, long manualAuditAt) {
    }

    /**
     * 点赞人列表的一行。
     *
     * <p><b>已退出家庭的成员也在列</b>（03 §3）：点赞是既成事实，人走了不该让"12 个赞"变成
     * "9 个赞"。所以查询走 LEFT JOIN，不按 {@code family_member.status} 过滤。
     *
     * <p>{@code role} 是家庭角色的权限档位（parent/relative/kid），不是"妈妈/爸爸"那种称谓——
     * 称谓在 {@code family_member_child_relation}，本期没有写接口，表里是空的。
     *
     * <p>这一项<b>只有创建者看得到</b>，其他人拿到 {@code null}（自己也一样：自己是什么角色本就知道，
     * 但列表里混着别人的行，按行区分"这行是我"会让前端多一个判断，而它本来也没有展示价值）。
     */
    public record LikeItem(long userId, String nickname, String role, boolean mine, long createdAt) {
    }

    /** 点赞接口的回执：本地先变、失败回滚的前端要拿权威计数覆盖本地值。 */
    public record LikeState(long diaryId, boolean liked, int likeCount) {
    }

    /**
     * 一条评论的数据库投影（含引用快照）。
     *
     * <p>{@code quoteContent}/{@code quoteAuthorName} 是<b>发表那一刻</b>的快照，不是联表查
     * 被引评论的现值：被引的评论随时可能被删，现查就只能显示"该评论已删除"，
     * 用户看不懂自己在回复什么（03 §2.4）。
     */
    public record CommentRow(long id, long diaryId, long authorUserId, String authorName,
                             String authorRelation,
                             String authorRole, Long quoteCommentId, String quoteContent,
                             String quoteAuthorName, String contentType, String content,
                             String status, String auditReason, long createdAt) {
    }

    /**
     * 评论的对外视图：{@link CommentRow} 加上 {@code mine} / {@code canDelete}。
     *
     * <p>{@code canDelete} 由服务端算：创建者能删任何人的，其他人只能删自己的且受
     * {@code comment.delete.own} 开关约束。前端只决定画不画那个「删除」。
     *
     * <p>{@code authorRelation} 是作者<b>对这个宝宝的称谓</b>（妈妈 / 外婆），和日记详情、
     * 生长记录用的是同一份：评论底下只写"家人"会让全家所有人长得一模一样，
     * 而家里最需要的恰恰是"这是谁说的"。为空（没设称谓 / 已离开家庭）时前端回落到昵称。
     */
    public record CommentView(long id, long authorUserId, String authorName, String authorRelation,
                              String authorRole,
                              boolean mine, Long quoteCommentId, String quoteContent,
                              String quoteAuthorName, String contentType, String content,
                              String auditStatus, String auditReason,
                              long createdAt, boolean canDelete) {

        public static CommentView of(CommentRow row, long viewerUserId, boolean canDelete) {
            return of(row, viewerUserId, canDelete, true);
        }

        /**
         * @param canSeeRole 只有创建者能看角色档位。给了 {@code false} 就把 {@code authorRole}
         *                   置空，而不是换成一个"看起来正常"的值——非空值会让前端以为拿到了真数据
         *                   并渲染成"家长/亲友/小孩"标签。
         *                   <p><b>自己那一行也一起置空</b>：列表不是"我的资料"页，为了一行自己
         *                   本就知道的信息让前端多一个 {@code mine ? 读 : 不读} 的分支不划算，
         *                   而且两个列表（点赞 / 评论）的规则还要各写一遍、极易写歪。
         */
        public static CommentView of(CommentRow row, long viewerUserId, boolean canDelete,
                                     boolean canSeeRole) {
            boolean mine = row.authorUserId() == viewerUserId;
            return new CommentView(row.id(), row.authorUserId(), row.authorName(),
                    row.authorRelation(),
                    canSeeRole ? row.authorRole() : null,
                    mine, row.quoteCommentId(), row.quoteContent(),
                    row.quoteAuthorName(), row.contentType(), row.content(),
                    row.status(), row.auditReason(), row.createdAt(),
                    canDelete);
        }
    }

    /**
     * 回收站里的一行。比 {@link DiaryRow} 多三样只有"已删除"才有的东西：
     * {@code deletedSeq}（恢复要拿它做 CAS 的比对值）、{@code purgeAt}（还剩多久可恢复）、
     * {@code deletedByUserId}（谁删的，"你能看到这条"的判定依据之一）。
     *
     * <p>不查 {@code audit_status='pass' OR 作者本人} 那条可见性：日记已经删了，
     * 这里要按"删除"这件事本身的权限来判断，而不是按阅读权限。
     */
    public record DeletedDiaryRow(long id, long familyId, long childId, String childName,
                                  long authorUserId, String authorName,
                                  String title, String textContent, int imageCount,
                                  long postTime, long deletedSeq, long deletedAt,
                                  long deletedByUserId, String deletedByName,
                                  long purgeAt, String auditStatus, String coverUrl) {
    }

    /**
     * 最近删除的响应项：{@link DeletedDiaryRow} 加上与"看的人"相关的两个派生字段。
     *
     * <p>{@code canRestore} 由服务端算，规则与删除严格对称（{@code 07 §5.2}）。
     * 不这么做的后果是：非作者成员看到一条自己无权恢复的记录，点一下 403——
     * 而 403 在 05 §全局状态里是"按钮本来就不该渲染"，等于把判断推给前端再错一次。
     */
    public record DeletedDiaryView(long id, long childId, String childName,
                                   String title, String textContent, int imageCount,
                                   long postTime, long deletedAt, long deletedByUserId,
                                   String deletedByName, boolean mine, String coverUrl,
                                   long purgeAt, int remainingDays, boolean canRestore) {

        private static final long DAY_MILLIS = 24 * 3600_000L;

        /**
         * {@code remainingDays} 向上取整：还剩 3 小时要说"1 天"，说"0 天"等于告诉用户已经过期了。
         * 已经过期的钳到 0（理论上进不了列表，但恢复失败后再查一次可能撞上）。
         */
        public static DeletedDiaryView of(DeletedDiaryRow row, long viewerUserId,
                                          boolean canRestore, long now) {
            long remaining = row.purgeAt() - now;
            int remainingDays = remaining <= 0 ? 0 : (int) ((remaining + DAY_MILLIS - 1) / DAY_MILLIS);
            return new DeletedDiaryView(row.id(), row.childId(), row.childName(),
                    row.title(), row.textContent(), row.imageCount(), row.postTime(),
                    row.deletedAt(), row.deletedByUserId(), row.deletedByName(),
                    row.authorUserId() == viewerUserId, row.coverUrl(), row.purgeAt(),
                    remainingDays, canRestore);
        }
    }

    /**
     * 到期回收站文件（{@code status='recycled' AND purge_at <= now}）。
     *
     * <p>只带清理任务需要的路径列，理由同 {@link OrphanAsset}；副本路径同样必须带。
     */
    public record PurgeCandidate(long id, String path, String previewPath, String thumbPath) {

        /** 这一行挂着的全部物理文件。 */
        public List<String> allPaths() {
            return diskPaths(path, previewPath, thumbPath);
        }
    }

    /** 家庭开关的一行。 */
    /** 家庭内的一个角色（配置页的 Tab）。名字来自快照，不是代码常量。 */
    public record RoleView(String roleCode, String roleName, int sortOrder) {
    }

    /**
     * 一格权限：某个角色能不能做某个操作。
     *
     * <p>扁平结构（7 项 × 3 角色 = 21 行）而不是"一项带三个布尔"：角色数量由模板决定，
     * 将来出现第 4 个角色时扁平结构不用改契约，嵌套布尔就得加字段。
     */
    public record RolePermissionView(String roleCode, String permCode, boolean allow) {
    }

    /** 配置页整包：角色 Tab + 权限格子，前端一次渲染完。 */
    public record RolePermissionMatrix(List<RoleView> roles, List<RolePermissionView> permissions) {
    }

    /**
     * 「成员 × 宝宝」的身份关系（可能一个成员对多个宝宝各有一条，比如妈妈对两个孩子都是"妈妈"）。
     *
     * <p>刻意不挂在成员行上：一家两个孩子时"妈妈"这个称谓对两个孩子都成立，
     * 存成成员字段就只能写一个（02 §1）。
     */
    public record MemberRelation(long memberId, long childId, String childName, String relation) {
    }

    /**
     * 成员列表的数据库投影：只带 SQL 查得出来的列，关系由用例层另查一次拼上。
     *
     * <p>拆成两个 record 是因为 {@link MemberItem} 里的 {@code relations} 是跨表聚合，
     * 塞进同一条 SQL 会让每行重复成员信息（一个成员两个宝宝就重复两行）。
     */
    public record MemberRow(long memberId, long userId, String username, String nickname,
                            String role, boolean isOwner, long joinedAt, String remark) {
    }

    /**
     * 成员列表的一行。
     *
     * <p>{@code canRemove} 由服务端算好：创建者不能移除自己（他要么转让、要么删除家庭），
     * 也不该给"移除创建者"这个按钮留位置——点了必然 3010，前端只是白弹一次。
     *
     * <p>{@code remark} 是创建者给这一行起的私称（"外婆""二姨"），<b>只有创建者拿到</b>。
     * 对普通成员（包括被备注的那个人自己）一律 {@code null}：这是别人对他的私人标注，
     * 本人看到"我在她那儿被标成隔壁老王"只会产生一次没有必要的解释。
     * {@code canRemark} 与它同步计算，前端只决定画不画那个入口，不重复实现"我是不是创建者"。
     */
    public record MemberItem(long memberId, long userId, String username, String nickname,
                             String role, boolean isOwner, long joinedAt, boolean mine, boolean canRemove,
                             String remark, boolean canRemark, List<MemberRelation> relations) {
    }

    /**
     * 一条邀请。
     *
     * <p>{@code familyName} / {@code childName} / {@code inviterName} 是给"我收到的邀请"列表用的：
     * 被邀请人只拿得到 inviteId，光看 id 不知道是谁邀请他进哪个家庭。
     *
     * <p>{@code expired} 是派生值而不是状态值：过期不改库（改库要靠定时任务，会有延迟窗口），
     * 判定一律用 {@code expire_at > now}（07 §4 第 1 步），所以这里只是把判断结果透出来。
     *
     * <p>{@code outcome} 把 {@code status} 与 {@code expired} 合成一个给展示用的五态：
     * {@code pending} / {@code accepted} / {@code rejected} / {@code revoked} / {@code expired}。
     * 存在的理由很具体：邀请方回执列表要显示"已过期"，而库里的 {@code status} 仍是 {@code pending}——
     * 前端若自己拿 {@code expireAt} 跟本地时钟比，手机时间不准就会把一条过期邀请显示成"等待中"，
     * 那正好是"点了报 4007 的死按钮"。判过没过期只有服务端的 {@code now} 算得准。
     *
     * <p>{@code acceptedAt} 是接受时刻（{@code accepted_at}）。只有 accepted 有值——
     * 拒绝与撤销没有落库时刻（08 的 {@code family_invite} 只建了 {@code accepted_at}），
     * 而这两件事一个"不需要时间"（撤销是邀请方自己点的），一个"有状态就够"
     * （用户问的是"她拒绝了还是没看到"，不是"她几点拒的"）。
     *
     * <p>{@code remark} 是发起邀请时创建者顺手写的成员备注（即"我怎么称呼他"）：
     * <b>只回给创建者</b>。被邀请人视角（{@code /invites/pending}）在 SQL 里就取成 NULL——
     * 跟成员列表的 {@code remark} 同一口径，不能把创建者的私称泄漏给被邀请人。
     */
    public record InviteView(long id, long familyId, String familyName,
                             String inviteeType, String inviteeValue, Long inviteeUserId,
                             String presetRole, Long childId, String childName,
                             String status, long expireAt, long createdAt,
                             long createdBy, String inviterName, boolean expired,
                             Long acceptedAt, String outcome, String remark) {
    }

    /** 家庭成员上限与当前人数（接受邀请前的一次性快照，真正兜底靠 CAS）。 */
    public record FamilyCapacity(long familyId, String status, int memberCount, int maxMembers) {
    }

    /**
     * 家庭删除流程的数据库快照：状态 + 两个时刻 + 创建者。
     *
     * <p>{@code freezeAt}/{@code purgeAvailableAt} 用包装类型：{@code active} 时两列都是 NULL，
     * 用 {@code long} 会把"没冻结"写成 0，前端拿到 1970 年的时间戳去算倒计时。
     */
    public record FamilyLifecycle(long familyId, String name, String status, long ownerMemberId,
                                  Long freezeAt, Long purgeAvailableAt) {

        public boolean frozen() {
            return "frozen".equals(status);
        }

        public boolean purging() {
            return "purging".equals(status);
        }
    }

    /**
     * 删除流程的对外视图（申请 / 撤销 / 二次确认三个接口共用一个形状）。
     *
     * <p>{@code remainingSeconds} 与 {@code canCancel} / {@code canConfirm} 都由服务端算：
     * 前端倒计时只是把同一个数往下拨，不重新实现"满 7 天才可确认"这条规则——
     * 规则写两处，必有一处先漂移。
     *
     * <p>{@code emptyFamily} 透出来是因为它决定了 {@code remainingSeconds} 恒为 0：
     * 空家庭跳过冷静期，前端不该显示"还剩 0 天"这种自相矛盾的倒计时。
     */
    public record FamilyDeletionView(long familyId, String name, String status,
                                     Long freezeAt, Long purgeAvailableAt,
                                     int remainingSeconds, boolean emptyFamily,
                                     boolean canCancel, boolean canConfirm) {

        private static final long SECOND_MILLIS = 1000L;

        public static FamilyDeletionView of(FamilyLifecycle lifecycle, boolean emptyFamily, long now) {
            int remainingSeconds = 0;
            if (lifecycle.purgeAvailableAt() != null) {
                long remaining = lifecycle.purgeAvailableAt() - now;
                // 向上取整：还剩 300ms 要说"1 秒"，向下取整会显示 0 却点不动
                remainingSeconds = remaining <= 0
                        ? 0
                        : (int) ((remaining + SECOND_MILLIS - 1) / SECOND_MILLIS);
            }
            boolean frozen = lifecycle.frozen();
            return new FamilyDeletionView(lifecycle.familyId(), lifecycle.name(), lifecycle.status(),
                    lifecycle.freezeAt(), lifecycle.purgeAvailableAt(), remainingSeconds,
                    emptyFamily, frozen, frozen && remainingSeconds == 0);
        }
    }

    /**
     * 相册的月份索引：一个月一行，带该月**准确的**图片数与封面。
     *
     * <p>{@code month} 是 {@code yyyy-MM}，按配置的时区偏移算出来的<b>本地月</b>，
     * 不是 UTC 月——{@code post_time} 存的是 UTC 毫秒，直接按 UTC 分月会让
     * "11 月 1 日 07:00 发的图"落进 10 月（UTC 还是 10 月 31 日 23:00）。
     *
     * <p>封面取该月**最新**一条日记的第 0 张图：相册从左到右、从上到下都是新的在前，
     * 封面反过来取最旧的那张会让人以为"这个月没发自拍"。
     */
    public record AlbumMonth(String month, int imageCount, String coverUrl,
                             int coverWidth, int coverHeight) {
    }

    /**
     * 相册里的一张图（跨日记的扁平流，前端按月折叠成宫格）。
     *
     * <p>为什么不用"一次返回一个月"的嵌套结构：那样一个月有 200 张时要么一次拉 200 条
     * （首屏白等），要么在月内再套一层游标（前端要维护两套分页状态）。
     * 扁平流只有一个游标，且{@code month} 字段让前端折叠成任意形状。
     *
     * <p>{@code monthTotal} 是该月总图数，由窗口函数在<b>游标过滤之前</b>算好，
     * 所以同一个月内翻页时它恒等于总数，不会"越翻越多"。
     *
     * <p>{@code sortNo} 是这张图在<b>那条日记内</b>的序号（0..8），只为游标存在：
     * 同一条日记的 9 张图 {@code postTime} 与 {@code diaryId} 完全相同，不带它翻页会整段跳过。
     * 前端不要拿它当"第几张照片"——跨日记的全局顺序是游标，不是序号。
     */
    public record AlbumImage(long fileId, String url, String previewUrl, String thumbUrl,
                             int width, int height,
                             long diaryId, int sortNo, long postTime, String month,
                             int monthTotal) {
    }

    /**
     * 相册「历史上的今天」摘要：当前范围（全家或某个宝宝）往年同月日的总张数 + 最多 3 张封面。
     *
     * <p>{@code count=0} 时 {@code coverUrls} 恒为空数组：前端据此整条不渲染入口横幅，
     * 不显示一个点进去空白的入口。
     */
    public record AlbumTodaySummary(int count, List<String> coverUrls) {
    }

    /**
     * 相册「历史上的今天」里的一张图（往年同月日的图片流，游标分页同相册）。
     *
     * <p>{@code day} 是这张图的<b>本地日</b>（{@code yyyy-MM-dd}），前端按它把图片折叠成
     * 「某年某月某日」的分组；{@code dayTotal} 是该日准确张数，由窗口函数在<b>游标过滤之前</b>算好，
     * 所以同一天内翻页时它恒等于总数，不会"越翻越多"。
     *
     * <p>{@code sortNo} 只为游标存在（同一条日记的 9 张图 {@code postTime} 与 {@code diaryId} 相同），
     * 不要拿它当"第几张照片"。
     */
    public record AlbumTodayImage(long fileId, String url, String previewUrl, String thumbUrl,
                                  int width, int height,
                                  long diaryId, int sortNo, long postTime, String day,
                                  int dayTotal) {
    }

    /**
     * 宝宝档案详情：编辑页回填 + 家人称谓管理共用一包。
     *
     * <p>三个 {@code can*} 都由服务端算：编辑看开关、删除只认创建者、设称谓看"是不是本人"，
     * 三条规则各写一份到前端，迟早与后端漂移成"按钮亮着、点了 403"。
     *
     * <p>{@code boundAccount} 是这个档案有没有被小孩账号绑定。它决定删除按钮的文案——
     * 删掉一个已绑定的档案，那个孩子下次登录会看不到任何东西，这事得说清楚。
     *
     * <p>{@code canUnbind} 单独给，不复用 {@code canDelete}：两者都是"仅创建者"，
     * 但一个是删档案、一个是把那个账号请出家庭，共用一位会让前端在文案上必然说错一件事。
     *
     * <p>{@code activeDiaryCount} 是"为什么现在不能删"的唯一依据：>0 时删除会被
     * {@code 403/3015} 拒绝。放在详情里而不是等用户点了才知道，是因为删除按钮
     * 点下去弹一个错误，比一开始就是灰的、旁边写着"还有 3 条记录"糟糕得多。
     * 当然，真正删的时候服务端会再数一次——前端拿到的数字随时可能过期。
     *
     * <p>{@code pendingDelete} / {@code purgeAt} 描述删除倒计时。待删除时所有 {@code can*}
     * 恒为 false（只读），只有 {@code canCancelDelete} 可能为真（创建者）。把只读编进
     * 响应里，而不是让前端自己判"删除中的宝宝该关哪些按钮"。
     */
    public record ChildDetail(long id, long familyId, String name, String gender, String birthday,
                              int birthOrder, int sortOrder,
                              Long avatarFileId, String avatarUrl,
                              Long backgroundFileId, String backgroundUrl,
                              double avatarFocusX, double avatarFocusY, double avatarZoom,
                              double backgroundFocusX, double backgroundFocusY, double backgroundZoom,
                              boolean boundAccount, int activeDiaryCount,
                              boolean pendingDelete, Long purgeAt, boolean canCancelDelete,
                              boolean canEdit, boolean canDelete, boolean canUnbind,
                              boolean canSetRelation, List<ChildRelationItem> relations) {
    }

    /**
     * 一个家人对某个宝宝的称谓。
     *
     * <p>{@code relation} 为 {@code null} 表示还没设（显示"家庭成员"），与空串区分：
     * 空串是"有人把称谓清空了"，语义上等价，但落到库里必须统一成 {@code null}——
     * 否则唯一约束与"有没有设过"两个判断会各按一半规则走。
     *
     * <p>{@code editable} 不是"这个成员能不能自己改"而是"**我**能不能改这条"：
     * 只有创建者恒为 {@code true}（含自己那条），其他人恒 {@code false}。
     */
    /**
     * 一个成员对某个宝宝的称谓（"妈妈·朵朵"）。
     *
     * <p>{@code isOwner} 与 {@code role} 分开：创建者身份人人可见（"谁是这家主人"藏不住也没必要藏），
     * 而权限档位只回给创建者——普通成员看到"我是小孩、他是家长"只会变成一次没法行动的对比。
     * 非创建者请求时 {@code role} 为 {@code null}，前端不要补默认值。
     */
    public record ChildRelationItem(long memberId, long userId, String nickname, String role,
                                    boolean isOwner, String relation, boolean mine, boolean editable) {
    }

    // ------------------------------------------------------------------ 生长记录

    /**
     * 一条生长记录的<b>库内形状</b>：三个测量值还是放大后的整数（毫米 / 克）。
     *
     * <p>为什么保留两套：放大只该在接口边界出现一次。若 Store 直接吐厘米，
     * 那么"600"这个数会在两处被除以 10（服务层、序列化层），小数点一挪就是 10 倍误差，
     * 而家长看到 6.0 cm 只会以为是程序坏了。
     */
    public record GrowthRow(long id, long childId, String measuredOn,
                            Integer heightMm, Integer weightG, Integer headMm,
                            long recordedBy, String recordedByName, String recordedByRelation,
                            long createdAt) {
    }

    /**
     * 列表里的一条：{@link GrowthRow} 换算成厘米/千克，并补上服务端算的 {@code ageMonths}。
     *
     * <p><b>月龄不落库、不缓存</b>：它由 {@code measuredOn − birthday} 得来，改生日它就该变。
     * 存下来一旦生日被编辑（档案支持改），曲线上的点会集体错位，而没有任何入口能修。
     *
     * <p>没量的一项给 {@code null} 而不是 0：0 cm 会被曲线画成一个贴地点，
     * 看着像"这个月一点没长"。
     *
     * <p>{@code recordedByRelation} 是记录人<b>对这个宝宝的称谓</b>（爸爸 / 妈妈 / 外婆），
     * 不是权限档位、也不是账号名。列表那一行要回答的是"谁量的"，而这家人互相认识的方式
     * 就是称谓——回落到 {@code recordedByName}（昵称，再兜账号名）只说明"没设称谓"，
     * 前端据此决定是写"爸爸记录"还是"家人记录"。没设称谓时为 {@code null}，
     * 由前端决定怎么兜：服务端写死"家人"就分不清"没设"与"设了但为空"。
     */
    public record GrowthItem(long id, String measuredOn, double ageMonths,
                             Double heightCm, Double weightKg, Double headCm,
                             String recordedByName, String recordedByRelation, long createdAt) {
    }

    /** 分页形状与回收站/管理端一致：{@code total + page + pageSize + items}。 */
    public record GrowthPage(long total, int page, int pageSize, List<GrowthItem> items) {
    }

    /**
     * 曲线上的一个点。
     *
     * <p>{@code ageMonths} 与列表里的一项是同一个数（同一个算法、同一次请求各算一遍），
     * 列表写"6 个月"、图上画在 5.6 个月，是分两处算的典型下场。
     */
    public record GrowthPoint(long recordId, String measuredOn, double ageMonths, double value) {
    }

    /**
     * 百分位参考曲线。{@code null} 的两种情况见 {@code docs/api/growth.md} §5：
     * 性别未知，或指标是头围（国标按月头围表本版未接入）。
     *
     * <p>三条线共用 {@code ageMonths} 横轴：让前端按索引取值，不用自己在三条线上各找一遍
     * "这个月龄对应第几个"。
     */
    public record GrowthReferenceView(String source, List<Integer> ageMonths,
                                      List<Double> p3, List<Double> p50, List<Double> p97) {
    }

    /**
     * 曲线数据：{@code unit} 由服务端给（体重 kg、另外两个 cm），前端不按 metric 猜。
     *
     * <p>{@code points} 只含<b>这个指标有值</b>的记录，按 {@code ageMonths} 升序：
     * 把没量体重的那些点也塞进来（value=null）会让折线断开，而断开的位置毫无意义。
     */
    public record GrowthSeries(String metric, String unit, GrowthReferenceView reference,
                               List<GrowthPoint> points) {
    }

    // ------------------------------------------------------------------ 疫苗接种

    /**
     * 宝宝接种表的一行（<b>库内形状</b>）：已经 JOIN 出目录名称、剂次月龄与记录人。
     *
     * <p>为什么把目录字段一起 JOIN 出来而不是逐行回查：一个宝宝一生 20–80 行，
     * 时间轴一次全量返回，逐行回查目录就是 80 次 1 行查询；而目录是只读的，
     * JOIN 之后不存在"读到一半目录变了"的一致性问题需要另开事务解决。
     *
     * <p>{@code vaccineId} / {@code schemeId} / {@code doseAgeMonth} / {@code doseIsFree}
     * 都是<b>可空</b>：自定义疫苗不挂目录，这些字段就是 NULL。不拿 0 当哨兵——
     * 0 会被误当成真实 id，而 id=0 在任何 JOIN 里都会静默匹配不到，故障表现为"名字消失"。
     *
     * <p>{@code schemeDoseTotal} 是方案的剂次总数（目录项的 {@code 第2/4剂} 分母），
     * 由子查询数出来：自定义项该列为 0，所以取分母时要先看 {@code doseTotal} 有没有值。
     *
     * <p>{@code vaccineSortNo} 只用于排序，不给前端——目录顺序是运营编的，
     * 让前端按它排会把"第几剂"的视觉顺序打乱。
     */
    public record VaccinationRow(long id, long childId, String source,
                                 String groupKey, String groupTitle,
                                 Long vaccineId, String vaccineCode, String vaccineName,
                                 String category, Integer vaccineSortNo,
                                 Long schemeId, String schemeName,
                                 String customName, int doseNo, Integer doseTotal,
                                 Integer schemeDoseTotal, Integer doseAgeMonth, Integer doseIsFree,
                                 String status, String plannedOn, int offsetDays,
                                 String vaccinatedOn, String place, String note, String skipReason,
                                 String recordedByName, long createdAt) {
    }

    /**
     * 目录：品种。只读，运营维护。
     *
     * <p>{@code status}（{@code active} / {@code hidden}）<b>不在 SQL 里过滤</b>：
     * 下架品种仍然要能显示名字——宝宝计划里还有它的行，过滤掉就是一串没有名字的空白卡片。
     * "能不能添加"由用例层按 active 判断。
     */
    public record VaccineRow(long id, String code, String name, String category, int autoAdd,
                             String preventDiseases, String targetGroup, String routeText,
                             String priceText, String introText, String contraText,
                             String contraindicationText, String cautionText,
                             String adverseReactionText, String catchupText,
                             String sourceNote, int sortNo, String status) {
    }

    /**
     * 疾病目录的一行（V27）：疫苗可预防的疾病，独立成表便于详情页按病种跳转。
     *
     * <p>{@code summary} 是列表与疾病页头部的一句话；{@code introText} / {@code preventionText}
     * 是疾病页正文。{@code status} 与疫苗一样不在 SQL 过滤（下架病种的历史引用仍要能显示名称）。
     */
    public record DiseaseRow(long id, String code, String name, String summary,
                             String introText, String preventionText,
                             String sourceNote, int sortNo, String status) {
    }

    /** 疫苗详情里的一个可预防疾病（只带跳转需要的 id 与名称）。 */
    public record VaccineDiseaseRef(long diseaseId, String name) {
    }

    /** 疾病页里"可预防本病的疫苗"一行；{@code added} 表示该宝宝计划里已有这个品种。 */
    public record DiseaseVaccineRef(long vaccineId, String code, String name, String category,
                                    boolean added, int groupCount) {
    }

    /** 疾病介绍页。{@code vaccines} 是该病对应的在架疫苗（含已在宝宝计划中的组数）。 */
    public record VaccinationDiseaseDetail(long diseaseId, String code, String name, String summary,
                                           String introText, String preventionText,
                                           String sourceNote, List<DiseaseVaccineRef> vaccines,
                                           String disclaimer) {
    }

    /** 目录：接种方案。一个品种可以有多套（五联的 2 月龄起 / 3 月龄起）。 */
    public record VaccineSchemeRow(long id, long vaccineId, String code, String name, String descText,
                                   int startMonth, int autoAdd, int isDefault, int sortNo) {
    }

    /**
     * 目录：剂次。{@code isFree} / {@code autoAdd} 这类列在库里是 INTEGER，
     * 这里也保持 {@code int}——让"0/1 转换"只发生在用例层一处，
     * 而不是在 MyBatis 的布尔类型处理器里悄悄发生（SQLite 驱动对 0/1 → boolean 的容忍度随版本变）。
     */
    public record VaccineDoseRow(long id, long schemeId, int doseNo, int ageMonth, int isFree,
                                 Integer minIntervalDays, String note) {
    }

    /**
     * 接种表里的一条。
     *
     * <p>{@code plannedOn} / {@code overdue} / {@code overdueDays} / {@code doseLabel} 全是
     * <b>服务端派生</b>：计划日由「{@code planned_on} 非空则用它，否则 生日+月龄+偏移」算出，
     * 逾期由"今天 > 计划日 + 14 天"算出。它们一条都不落库——改生日、改计划日都会让它们变，
     * 存下来就一定漂移（与生长记录的月龄同一条理由）。
     *
     * <p>{@code can*} 六个标志是<b>派生值，不是权限</b>：同时表达"有没有权限"和"轮到没轮到这一剂"。
     * 前端只按它们置灰，不自己扫同组行——两处判断必然漂移，而漂移之后用户看到的
     * "为什么这针点不了"就没有唯一答案了。
     *
     * <p>{@code groupIndex} 是<b>同品种内的组序号</b>（第几组，从 1 开始）。重复添加是允许的，
     * 所以"五联 第2组"必须能和"五联 第1组"区分开；单组时前端不显示它。
     */
    public record VaccinationItem(long id, String source,
                                  String groupKey, String groupTitle, int groupIndex,
                                  Long vaccineId, String vaccineCode, String vaccineName,
                                  String customName, String category,
                                  Long schemeId, String schemeName,
                                  int doseNo, Integer doseTotal, String doseLabel, Boolean isFree,
                                  String plannedOn, int offsetDays,
                                  String status, boolean overdue, int overdueDays,
                                  String vaccinatedOn, String place, String note, String skipReason,
                                  String recordedByName, long createdAt,
                                  boolean canRecord, boolean canUndo, boolean canSkip,
                                  boolean canRemove, boolean canRemoveGroup, boolean canShift) {
    }

    /**
     * 时间轴的一段（出生 / 1月龄 / 6月龄 / 其他）。
     *
     * <p>{@code ageMonth} 为 null 的段是"其他"：自定义疫苗没填计划日时算不出月龄，
     * 塞进任何一个真实月龄段都是编造。前端把它排在最后。
     */
    public record VaccinationStageGroup(String stageLabel, Integer ageMonth, List<VaccinationItem> items) {
    }

    /**
     * "下次接种"。
     *
     * <p>只在 {@code pending} 里挑，{@code skipped} 永远不会出现在这里——"不打了"不是"下次打"。
     * 优先挑今天之后最近的一剂；全表都逾期时退回挑最早的那一剂，
     * 否则首页会显示"暂无下次接种"，而实际上有三针该补。
     */
    public record VaccinationNext(long itemId, String title, String doseLabel,
                                 String plannedOn, int daysUntil) {
    }

    /**
     * 概览计数。
     *
     * <p>{@code total/done/pending/skipped} <b>永远按全量算</b>，不随 {@code includeSkipped} 变——
     * 打开"显示全部"时"已接种 3/27"跳成"3/25"，用户会以为数据被改了。
     *
     * <p>{@code hiddenSkipped} 是被过滤掉的行数：前端要显示"已隐藏 2 项不接种"，
     * 否则家长会以为那两针丢了。
     */
    public record VaccinationSummary(int total, int done, int pending, int skipped,
                                     int hiddenSkipped, int overdue, VaccinationNext next) {
    }

    /** 接种表整页。{@code today} 由服务端给：前端时钟不可信，逾期判断两边必须同一天。 */
    public record VaccinationTimeline(long childId, String birthday, String today, boolean includeSkipped,
                                      VaccinationSummary summary, List<VaccinationStageGroup> groups) {
    }

    /** 疫苗库里某个品种"已在计划中"的一组（一次添加 = 一组）。 */
    public record VaccinationGroupDigest(String groupKey, int groupIndex, String title,
                                         int doseCount, int doneCount, int pendingCount, int skippedCount) {
    }

    /** 疫苗库的一行。{@code groupCount} 只用于显示"已添加 2 组"，不代表"不能再加"。 */
    public record VaccinationCatalogItem(long vaccineId, String code, String name,
                                         String category, boolean autoAdd,
                                         int doseTotal, boolean allFree, int schemeCount,
                                         String priceHint, String preventHint,
                                         int groupCount, List<VaccinationGroupDigest> groups) {
    }

    /** 详情页的一个剂次槽位。{@code ageMonth} 是推荐月龄，不是"必须到月龄才能打"。 */
    public record VaccinationDoseView(int doseNo, int ageMonth, boolean isFree, String note) {
    }

    /** 详情页的一套方案 + 这套方案在宝宝计划里的组。 */
    public record VaccinationSchemeView(long schemeId, String name, String descText, int startMonth,
                                        boolean isDefault, boolean autoAdd,
                                        List<VaccinationDoseView> doses,
                                        int groupCount, List<VaccinationGroupDigest> groups) {
    }

    /**
     * 疫苗详情。
     *
     * <p>{@code introText} / {@code contraText} 是<b>文案</b>，不是系统判断依据——
     * 尤其是流感那句"首次接种且 9 岁以下通常需 2 剂"，代码里没有任何地方读它。
     * 服务端不给"建议接种 / 不建议接种"，也不判断禁忌是否命中。
     */
    public record VaccinationDetail(long vaccineId, String code, String name,
                                    String category, boolean autoAdd, boolean allFree,
                                    String preventDiseases, String targetGroup, String routeText,
                                    String priceText, String introText, String contraText,
                                    String contraindicationText, String cautionText,
                                    String adverseReactionText, String catchupText,
                                    String sourceNote, List<VaccineDiseaseRef> diseases,
                                    List<VaccinationSchemeView> schemes,
                                    String disclaimer) {
    }

    /**
     * 添加结果。
     *
     * <p>{@code skippedDoses} 是本次<b>没加进来</b>的前几剂（{@code startDoseNo − 1}），
     * 与 {@code status='skipped'}（这个不打了）<b>不是一回事</b>，别混用一个字段。
     */
    public record VaccinationAdded(String groupKey, int groupIndex,
                                   List<VaccinationItem> created, int skippedDoses) {
    }

    /** 平移后挪动过的一剂。{@code plannedOn} 是挪完的新计划日。 */
    public record VaccinationShiftedItem(long id, String plannedOn) {
    }

    /** 状态机执行后的结果。{@code shiftedCount=0} 表示这次没有后续剂次被顺延。 */
    public record VaccinationUpdateResult(VaccinationItem item, int shiftedCount,
                                          List<VaccinationShiftedItem> shiftedItems) {
    }

    /** 移除结果。{@code deletedDoses} 让前端能说"已移除第 1–4 剂"，而不是只说"已移除 4 项"。 */
    public record VaccinationRemoved(int deletedCount, List<Integer> deletedDoses, int skippedRemoved) {
    }

    /** 5021 的"将新增什么"——弹窗靠它写"将新增 3 剂（第 2–4 剂），作为第 2 组"。 */
    public record VaccinationWillCreate(int startDoseNo, int doseCount) {
    }

    /**
     * 409/5021 的 payload：<b>提醒，不是拒绝</b>。
     *
     * <p>带 {@code confirm=true} 重发同一请求必定成功——这是这个码的硬要求。
     * 若确认后还报同一个错，用户就彻底没有出路了（设计稿 §3.9）。
     */
    public record VaccinationDuplicateAlert(List<VaccinationGroupDigest> duplicates,
                                            VaccinationWillCreate willCreate) {
    }

    /** 400/1057 的 payload：点名缺的是哪一针，前端据此直接开那一剂的记录弹层。 */
    public record VaccinationGap(long itemId, int doseNo, String title) {
    }

    /**
     * 400/1057 的响应体：{@code data.firstGap}。
     *
     * <p>包一层而不是直接把 {@link VaccinationGap} 当 {@code data}：{:@code 409/5021} 的
     * {@code data} 是一个带两个字段的对象，两者形状一致，前端不必为两个错误写两种取值方式。
     */
    public record VaccinationOrderBlock(VaccinationGap firstGap) {
    }

    // ------------------------------------------------------------------ 管理端

    /**
     * 管理员专区概览：四个数字加三个"体量"。
     *
     * <p>分成 {@code userCount}（全部未删）与 {@code activeUserCount}：两者相差的数量就是
     * "注册了但没进来 / 被停用"的人。只给一个总数，运营看不出是"没人用"还是"人进不来"。
     *
     * <p>{@code todaySmsCount} 只统计<b>发送成功</b>的（{@code result='ok'}）。失败也算进去的话，
     * 这个数字会掩盖"通道在报错但接口看着正常"——那正是最该被看见的事故。
     */
    public record AdminOverviewView(long userCount, long activeUserCount, long disabledUserCount,
                                    long todayNewUsers, long familyCount, long childCount,
                                    long todaySmsCount, long usableInviteCount) {
    }

    /**
     * 用户列表的一行。
     *
     * <p>{@code phone} 是登录凭证里的号码，不是资料字段——管理员核对"这个号是谁"全靠它，
     * 所以管理端显示完整号码而不是脱敏值（这是内部页面，脱敏反而挡住核对）。
     *
     * <p>{@code lastAdmin} / {@code self} 都由服务端算好：前者是"禁用它就没人能管了"，
     * 后者是"别把自己锁在门外"。前端据此把按钮画成灰的；服务端仍会再拦一次——
     * 这两个数字随时可能因为别人同时操作而过期。
     */
    public record AdminUserRow(long id, String username, String nickname, String status,
                               String registerSource, long registeredAt, Long lastLoginAt,
                               String phone, boolean hasPassword, boolean wechatBound,
                               boolean isAdmin, boolean lastAdmin, boolean self) {
    }

    /** 用户详情：列表那行 + 角色全集 + 所属家庭。 */
    public record AdminUserDetailView(long id, String username, String nickname, String status,
                                      String registerSource, long registeredAt, Long activatedAt,
                                      Long lastLoginAt, String phone, boolean hasPassword,
                                      boolean wechatBound, boolean isAdmin, boolean lastAdmin,
                                      boolean self, List<String> roleCodes,
                                      List<AdminUserFamily> families) {
    }

    /** 用户所属的一个家庭。{@code memberStatus} 会区分 active 与已退出/被移出。 */
    public record AdminUserFamily(long familyId, String name, String memberRole, boolean isOwner,
                                     String memberStatus) {
    }

    /**
     * 一页用户。
     *
     * <p>{@code total} 是全量命中数而不是本页条数：前端要画"共 37 人 / 第 2 页"，
     * 让它自己累加会算错——筛条件一变就得清零重算。
     */
    public record AdminUserPage(long total, int page, int pageSize, List<AdminUserRow> items) {
    }

    /**
     * 一个枚举取值：{@code value} 提交用，{@code label} 给人看。
     *
     * <p>文案由服务端下发，和 {@code label} / {@code hint} 同理：前端不该为
     * "enforce 该显示成什么"维护一份会漂移的副本。
     */
    public record ConfigOption(String value, String label) {
    }

    /**
     * 一行系统配置。{@code label} / {@code hint} 由白名单给出，不存库——文案跟着代码走。
     * {@code options} 只对 enum 非空（其余为 null），前端据此渲染单选，不自己猜值域。
     */
    public record AdminConfigItem(String key, String value, String valueType,
                                  String label, String hint, List<ConfigOption> options,
                                  Long updatedBy, long updatedAt) {
    }

    /**
     * 一条管理操作审计。
     *
     * <p>{@code beforeJson} / {@code afterJson} 原样存库、原样返回：这里不做"翻译成中文"，
     * 翻译会把事实变成解释，而审计要的是事实。
     */
    public record AdminAuditRow(long id, long operatorId, String operatorName,
                                String targetType, Long targetId, String action,
                                String beforeJson, String afterJson, long createdAt) {
    }

    /** 一页审计。与 {@link AdminUserPage} 同一套分页口径。 */
    public record AdminAuditPage(long total, int page, int pageSize, List<AdminAuditRow> items) {
    }
}
