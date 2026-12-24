package io.github.lemnum.growth.application.diary;

import io.github.lemnum.growth.application.error.BizException;
import io.github.lemnum.growth.application.family.FamilyService;
import io.github.lemnum.growth.application.model.Views.ChildBrief;
import io.github.lemnum.growth.application.model.Views.ChildView;
import io.github.lemnum.growth.application.model.Views.DeletedDiaryRow;
import io.github.lemnum.growth.application.model.Views.DeletedDiaryView;
import io.github.lemnum.growth.application.model.Views.DiaryCalendarDay;
import io.github.lemnum.growth.application.model.Views.DiaryCard;
import io.github.lemnum.growth.application.model.Views.DiaryChildRef;
import io.github.lemnum.growth.application.model.Views.DiaryLocation;
import io.github.lemnum.growth.application.model.Views.DiaryRow;
import io.github.lemnum.growth.application.model.Views.DiaryView;
import io.github.lemnum.growth.application.model.Views.FileAssetView;
import io.github.lemnum.growth.application.model.Views.ImageRef;
import io.github.lemnum.growth.application.model.Views.MemberView;
import io.github.lemnum.growth.application.audit.AuditDispatcher;
import io.github.lemnum.growth.application.port.DiaryStore;
import io.github.lemnum.growth.application.port.FileStore;
import io.github.lemnum.growth.application.port.IdempotencyStore;
import io.github.lemnum.growth.application.port.SystemConfigPort;
import io.github.lemnum.growth.common.business.diary.DiaryPeriods;
import io.github.lemnum.growth.common.domain.diary.AuditSegments;
import io.github.lemnum.growth.common.domain.diary.Diary;
import io.github.lemnum.growth.common.domain.diary.DiaryAccessPolicy;
import io.github.lemnum.growth.common.domain.diary.DiaryAuditStatus;
import io.github.lemnum.growth.common.domain.diary.DiaryContent;
import io.github.lemnum.growth.common.domain.diary.DiaryEditDecision;
import io.github.lemnum.growth.common.domain.diary.DiaryEvent;
import io.github.lemnum.growth.common.domain.diary.DiaryPlace;
import io.github.lemnum.growth.common.domain.diary.DiaryPlaceInput;
import io.github.lemnum.growth.common.domain.diary.DiaryRecycleBin;
import io.github.lemnum.growth.common.domain.diary.DiaryRepository;
import io.github.lemnum.growth.common.domain.family.MemberActor;
import java.time.Clock;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 成长日记用例：发布、详情、编辑、删除、时间轴。
 *
 * <p>四条不能动的规则：
 * <ol>
 *   <li>{@code family_id} 由 {@code child.family_id} 推导，绝不接受前端各传一个（否则能把日记发到别人家孩子名下）</li>
 *   <li>日记不对外：所有读取都先过家庭成员校验，URL 里出现 diary_id 也要再校验一次</li>
 *   <li>发布必须幂等：同一个 {@code requestId} 只出一条日记（弱网连点是真实场景，不是理论问题）</li>
 *   <li><b>审核调用必须在事务外</b>：真实实现是 HTTP 往返，SQLite 单写者，塞进事务会把整库锁住（07 §0.3）</li>
 * </ol>
 *
 * <p><b>为什么发布不用 {@code @Transactional} 而用 {@link TransactionTemplate}</b>：
 * 幂等要做"先查 → 事务内写 → 撞唯一键再查"，catch 必须发生在事务边界之外。注解式事务在方法抛异常时
 * 整笔回滚且没有可插入的收尾逻辑，所以这里外层编排、内层编程式事务。
 */
@Service
public class DiaryService {

    private static final Logger log = LoggerFactory.getLogger(DiaryService.class);

    /** 单页上限：前端上拉一屏 10 条足够，硬上限防止 pageSize=999999 扫库。 */
    private static final int MAX_PAGE_SIZE = 50;
    private static final int DEFAULT_PAGE_SIZE = 10;
    private static final int MAX_SEARCH_KEYWORD = 50;
    private static final int ON_THIS_DAY_LIMIT = 50;
    private static final int MAX_IMAGES = 9;
    private static final int MAX_TITLE = 60;
    private static final int MAX_TEXT = 2000;
    /** 地点名称/详细地址的长度上限（V24）。地点来自选点，正常远小于这两个数。 */
    private static final int MAX_LOCATION_NAME = 100;
    private static final int MAX_LOCATION_ADDRESS = 200;

    /** 审核三态。库里的值是 07 §3.3 那张可见性表的键，不能改名。 */
    public static final String AUDIT_PASS = "pass";
    public static final String AUDIT_AUDITING = "auditing";
    public static final String AUDIT_REJECT = "reject";

    /** 幂等键的作用域：唯一键是 (user_id, idem_key)，endpoint 只作记录，不进索引。 */
    private static final String ENDPOINT_POST = "POST:/api/families/{familyId}/diaries";
    private static final long IDEM_TTL_MILLIS = 24 * 3600_000L;
    private static final long DAY_MILLIS = 24 * 3600_000L;

    /** 回收站保留天数：配置缺失或写坏时的兜底，与 V3 种子里的 {@code file_retention_days} 一致。 */
    private static final int DEFAULT_RETENTION_DAYS = 30;

    /**
     * 保留期下限。配置能改，但改不到 7 天以下——回收站的意义是"手滑还能救"，
     * 保留 1 天等于没有回收站，而用户是隔几天才回来找的。
     */
    private static final int MIN_RETENTION_DAYS = 7;
    private static final String KEY_RETENTION_DAYS = "file_retention_days";
    private static final Pattern REQUEST_ID = Pattern.compile("^[A-Za-z0-9_-]{8,64}$");

    private final DiaryStore diaries;
    /** 写路径的聚合仓储：状态机与审核分段规则在 common:domain 的 Diary 里，这里只做装配与落库。 */
    private final DiaryRepository diaryRepository;
    private final FileStore files;
    private final IdempotencyStore idempotency;
    private final FamilyService familyService;
    /** 审核在后台跑，这里只负责"排进队列"，见 {@link AuditDispatcher}。 */
    private final AuditDispatcher auditDispatch;
    private final SystemConfigPort config;

    /**
     * 只有"详情页要一起下发的互动状态"会用到它：{@code likedByMe} 与 {@code canComment}。
     *
     * <p>不把这两个判断各抄一份到本类里——{@code canComment} 是"家庭可写 + 开关允许"两条规则的合取，
     * 抄一份就多一处会漂移的地方，而漂移的后果是"按钮亮着、点了 403"。
     */
    private final DiaryInteractionService interactions;

    private final TransactionTemplate tx;
    private final Clock clock;
    /** 本地时区偏移（分钟），与相册同一项配置：归档日历、按月/按日过滤、历史上的今天都按它算。 */
    private final int tzOffsetMinutes;

    public DiaryService(DiaryStore diaries, DiaryRepository diaryRepository, FileStore files,
                        IdempotencyStore idempotency,
                        FamilyService familyService, AuditDispatcher auditDispatch,
                        SystemConfigPort config, DiaryInteractionService interactions,
                        TransactionTemplate tx, Clock clock,
                        @Value("${app.album.tz-offset-minutes:480}") int tzOffsetMinutes) {
        DiaryPeriods.validateTzOffset(tzOffsetMinutes);
        this.diaries = diaries;
        this.diaryRepository = diaryRepository;
        this.files = files;
        this.idempotency = idempotency;
        this.familyService = familyService;
        this.auditDispatch = auditDispatch;
        this.config = config;
        this.interactions = interactions;
        this.tx = tx;
        this.clock = clock;
        this.tzOffsetMinutes = tzOffsetMinutes;
    }

    /** 发布结果：客户端要按 {@code auditStatus} 决定"回时间轴"还是"提示审核中"。 */
    public record PostResult(long diaryId, String auditStatus) {
    }

    /**
     * 恢复结果。
     *
     * @param missingImages 已经被物理清理的图片 {@code sort_no}，前端按位置留灰格。
     *                      <b>不要重排</b>——重排会让用户以为图被换过（07 §5.3）
     */
    public record RestoreResult(long diaryId, List<Integer> missingImages, int imageCount) {
    }

    /**
     * 删除结果。
     *
     * <p>把 {@code remainingDays} 回给前端：提示语"已移入回收站，30 天后自动删除"里的 30
     * 不该由前端写死——保留期是可配的，写死就会出现"提示 30 天、实际 7 天"的错位。
     */
    public record DeleteResult(long diaryId, long purgeAt, int remainingDays) {
    }

    /**
     * 清空回收站的结果。
     *
     * <p>两个数字都要回给前端：{@code diaries} 用于提示"已永久删除 3 条记录"，
     * {@code files} 是同一批记录的图片数（用户更关心的是"照片是不是也没了"）。
     * 两者都可能为 0——回收站本来就是空的，这不是错误。
     */
    public record EmptyResult(int diaries, int files) {
    }

    /**
     * 发布日记（幂等）。
     *
     * <p>{@code postTime} 允许早于当前时间（补录），为空则取当前时间。
     * 业务时间与创建时间分两列存，混用会让补录彻底打乱时间线。
     *
     * @param fileIds   已经上传拿到的图片 ID，顺序即展示顺序。空表示纯文字
     * @param requestId 客户端生成的幂等键；空表示不做幂等保护（仅兼容老客户端）
     * @return 日记 ID + 审核状态；同一 {@code requestId} 重复提交返回首次的 ID 与最新状态
     */
    public PostResult post(long userId, long familyId, long childId, String title, String text,
                           List<Long> fileIds, Long postTime, String requestId) {
        return post(userId, familyId, childId, title, text, fileIds, postTime, null, requestId);
    }

    /**
     * 发布日记（带地点）。
     *
     * <p>{@code location} 为 null 或各项全空表示不标地点。地点四列由这里统一归一化：
     * 名称与地址 trim 后空即 null；只有坐标没有名称视为非法（展示端没有可显示的文字）；
     * 经纬度必须成对且在合法范围内——半对坐标会让 {@code wx.openLocation} 直接失败。
     */
    public PostResult post(long userId, long familyId, long childId, String title, String text,
                           List<Long> fileIds, Long postTime, DiaryLocation location,
                           String requestId) {
        return post(userId, familyId, List.of(childId), title, text, fileIds, postTime, location,
                requestId);
    }

    /**
     * 发布日记（多宝宝关联，V26）：一条日记同时出现在 {@code childIds} 里每个宝宝的首页时间轴。
     *
     * <p>{@code childIds} 至少 1 个，去重后按家庭宝宝顺序落库，第一个是主归属（{@code diary.child_id}）。
     * 老客户端只传单宝宝时由调用方归一化成单元素数组，这里行为与改造前一致。
     */
    public PostResult post(long userId, long familyId, List<Long> childIds, String title, String text,
                           List<Long> fileIds, Long postTime, DiaryLocation location,
                           String requestId) {
        String idemKey = normalizeRequestId(requestId);
        DiaryPlace normalizedLocation = DiaryPlace.normalize(placeInput(location));

        // 快路径：绝大多数重试走这里（用户点"重试"、前端自动重发）。
        // 多读一次是为了拿到真实审核状态——重试时不能假装"已通过"。
        if (idemKey != null) {
            Optional<Long> done = findIdempotent(userId, idemKey);
            if (done.isPresent()) {
                return replay(userId, familyId, done.get());
            }
        }

        // 在事务外先归一化：审核任务要用和落库完全相同的一份图片顺序，
        // 两边各算一次迟早会不一样（尤其去重规则将来变的时候）
        List<Long> images = DiaryContent.normalizeFileIds(fileIds);

        try {
            Long diaryId = tx.execute(status -> doPost(userId, familyId, childIds, title, text,
                    images, postTime, normalizedLocation, idemKey));
            // 事务已提交，内容已经安全落库（状态 auditing）。审核排进后台，接口立刻返回——
            // 用户不该为了一个"结论"在发布按钮上干等几十秒
            auditDispatch.submitDiary(diaryId, userId, trimToNull(title), trimToNull(text), images);
            return new PostResult(diaryId, AUDIT_AUDITING);
        } catch (DuplicateRequestException ex) {
            // 事务已回滚（那条重复的日记没落库）。回查拿到并发请求写入的结果直接返回，
            // 前端仍然只看到一个 diaryId；查不到说明对方还在处理，让它稍后重试。
            Optional<Long> done = findIdempotent(userId, ex.requestId);
            if (done.isPresent()) {
                log.info("重复提交命中唯一键，返回首次结果 userId={} requestId={} diaryId={}",
                        userId, ex.requestId, done.get());
                return replay(userId, familyId, done.get());
            }
            throw BizException.conflict(5002, "请求正在处理，请稍后再试");
        }
    }

    /**
     * 事务内逻辑：鉴权 → 校验 → 写日记（auditing）+ 关联宝宝 → 绑定图片 → 记幂等键（最后一条，撞键即整笔回滚）。
     *
     * <p>绑定放最后一步之前而不是发布之后：绑不上（图被别人抢走/不是自己传的）必须让整条日记回滚。
     * 留一条 {@code image_count=2} 但 {@code diary_image} 只有 1 行的记录，详情页会永远少一张图，
     * 而且没有任何入口能修。
     */
    private long doPost(long userId, long familyId, List<Long> requestedChildIds,
                        String title, String text,
                        List<Long> images, Long postTime, DiaryPlace location, String idemKey) {
        MemberView member = familyService.requireMember(familyId, userId, true);
        // 逐个校验归属家庭 + 非待删除，并按家庭宝宝顺序归一化；主归属取第一个
        List<Long> childIds = resolveChildIds(familyId, requestedChildIds);
        if (!familyService.switchAllows(familyId, member, "diary.post")) {
            throw BizException.forbidden(3007, "创建者已关闭发日记权限");
        }

        // 内容值对象负责归一与校验（至少一项 1008 先于长度 1009/1010，与契约一致）
        DiaryContent content = DiaryContent.of(title, text, images.size());
        long now = clock.millis();
        long effectivePostTime = Diary.resolvePostTime(now, postTime, now);

        // 先落 auditing：审核在后台做（网络 IO 不能进事务），回来再回填分段结果。
        // 空段直接 pass（聚合的 AuditSegments.initial 决定）：没写东西就没有"没过"这回事
        Diary diary = Diary.draft(familyId, userId, content, location, effectivePostTime, images.size());
        long diaryId = diaryRepository.create(familyId, childIds, member.id(), userId, diary, now);
        diary.markPersisted(diaryId, now);
        consumeEvents(diary);

        for (int i = 0; i < images.size(); i++) {
            bindImage(userId, familyId, diaryId, images.get(i), i);
        }

        if (idemKey != null) {
            // 放最后：撞唯一索引时前面写的 diary 随事务回滚，不会留下孤儿日记
            boolean saved = idempotency.saveResult(userId, idemKey, ENDPOINT_POST,
                    Long.toString(diaryId), now, now + IDEM_TTL_MILLIS);
            if (!saved) {
                throw new DuplicateRequestException(idemKey);
            }
        }
        return diaryId;
    }

    /**
     * 多宝宝关联参数归一化（发布 / 编辑共用一份）：
     * <ul>
     *   <li>null / 空数组 / 含空或非正 id → 400/1000</li>
     *   <li>去重后逐个校验属于本家庭（404/4005）且不在待删除期（403/3020）</li>
     *   <li>保持传入顺序输出：<b>第一个即主归属</b>（客户端把入口宝宝 / 原主归属放第一位）。
     *       不再按家庭宝宝顺序重排——否则从某个宝宝首页进来写的日记，主归属会被改成
     *       家庭列表第一个，与用户看到的「给谁写的」不一致</li>
     * </ul>
     */
    private List<Long> resolveChildIds(long familyId, List<Long> rawChildIds) {
        if (rawChildIds == null || rawChildIds.isEmpty()) {
            throw BizException.badRequest(1000, "请至少选择一个宝宝");
        }
        Set<Long> requested = new LinkedHashSet<>();
        for (Long childId : rawChildIds) {
            if (childId == null || childId <= 0) {
                throw BizException.badRequest(1000, "宝宝参数不合法");
            }
            requested.add(childId);
        }
        List<ChildBrief> familyChildren = familyService.listChildren(familyId);
        Map<Long, ChildBrief> byId = new HashMap<>(familyChildren.size() * 2);
        for (ChildBrief child : familyChildren) {
            byId.put(child.id(), child);
        }
        for (Long childId : requested) {
            ChildBrief child = byId.get(childId);
            if (child == null) {
                throw BizException.notFound(4005, "宝宝档案不存在");
            }
            if (child.pendingDelete()) {
                throw BizException.forbidden(3020, "这个宝宝正在删除中，期间只能查看");
            }
        }
        return new ArrayList<>(requested);
    }

    /**
     * 认领一张图：CAS 绑定 → 冗余宽高写 {@code diary_image}。
     *
     * <p>宽高从 {@code file_asset} 复制过来，不重复探测：探测过的值就那一份，
     * 两处各算一次迟早会对不上（尤其 WebP 这种"有时读得出有时读不出"的格式）。
     */
    private void bindImage(long userId, long familyId, long diaryId, long fileId, int sortNo) {
        if (!files.bindToDiary(fileId, diaryId, familyId, userId)) {
            // 四种原因合并成一句：不存在 / 不是本家庭的 / 不是我上传的 / 已被别的日记抢走。
            // 分开报会把"这个 fileId 存在"的信息漏给不该知道的人
            throw BizException.badRequest(1017, "图片无效或已被使用，请重新选择");
        }
        FileAssetView asset = files.findAsset(fileId)
                .orElseThrow(() -> BizException.badRequest(1017, "图片无效或已被使用，请重新选择"));
        files.insertDiaryImage(diaryId, fileId, sortNo, asset.width(), asset.height());
    }

    /** 视图层地点 → 领域入参（归一化与校验在 DiaryPlace.normalize，文案与 1000 码一致）。 */
    private static DiaryPlaceInput placeInput(DiaryLocation location) {
        if (location == null) {
            return null;
        }
        return new DiaryPlaceInput(location.name(), location.address(),
                location.latitude(), location.longitude());
    }

    /** 幂等命中时重放首次结果：状态取库里最新的，不能假设"上次是通过的"。 */
    private PostResult replay(long userId, long familyId, long diaryId) {
        Optional<DiaryRow> row = diaries.findRow(familyId, diaryId, userId);
        if (row.isEmpty()) {
            // 首条已被作者删掉（或状态不再可见）。仍返回同一个 id：幂等只保证"不再新建一条"
            return new PostResult(diaryId, "deleted");
        }
        DiaryRow current = row.get();
        if (AUDIT_REJECT.equals(current.auditStatus())) {
            throw BizException.badRequest(1014, current.auditRejectReason() == null
                    ? "内容未通过审核，请修改后重试" : current.auditRejectReason());
        }
        return new PostResult(diaryId, current.auditStatus());
    }

    /**
     * 日记详情。
     *
     * <p>读操作不要求家庭 {@code writable}：冷静期（frozen）里成员仍要能看到已有内容（07 §2.2）。
     *
     * <p>{@code likedByMe} / {@code canLike} / {@code canComment} 一并下发，前端不自己判：
     * <ul>
     *   <li>{@code canLike} = 家庭可写 + {@code diary.like} 开关，交给互动域算；</li>
     *   <li>{@code canComment} 还要叠加 {@code diary.comment} 开关，同样交给互动域算。</li>
     * </ul>
     * 两条都是"能不能<b>再</b>做"，不是"能不能撤销"：取消点赞与取消自己的评论不受开关约束。
     */
    public DiaryView detail(long userId, long familyId, long diaryId) {
        return detail(userId, familyId, diaryId, null);
    }

    /**
     * 日记详情（可指定查看宝宝）。
     *
     * @param childId 从哪个宝宝首页点进来的；若这条日记关联了该宝宝，单值字段
     *                {@code childId/childName/childBirthday/authorRelation} 按这个宝宝算；
     *                不传或不在关联内则回落主归属（老客户端不传，行为与改造前一致）
     */
    public DiaryView detail(long userId, long familyId, long diaryId, Long childId) {
        MemberView member = familyService.requireMember(familyId, userId, false);
        DiaryRow row = diaries.findRow(familyId, diaryId, userId, childId)
                .orElseThrow(() -> BizException.notFound(4006, "日记不存在或已删除"));
        List<DiaryChildRef> children = diaries.listChildren(diaryId);
        if (children.isEmpty()) {
            // 兜底：极老数据或异常数据没有关联行时，按主归属补一条，响应形状不破
            children = List.of(new DiaryChildRef(row.childId(), row.childName(),
                    row.childBirthday(), true));
        }
        return DiaryView.of(row, userId,
                canEdit(row, member, userId),
                canModify(row.authorUserId(), member, userId),
                interactions.hasLiked(diaryId, userId),
                interactions.canLike(member),
                interactions.canComment(member),
                files.listImages(diaryId),
                children);
    }

    /**
     * 编辑：标题、正文、图片、日子、地点、关联宝宝都可改。
     *
     * <p>**只有作者本人能编辑，家庭创建者也不行**；审核中改写报 5003。判定与分段状态在
     * common:domain 的 Diary 聚合里（[Diary.edit] / [DiaryAuditStatus]），这里只负责编排事务、
     * 校验多宝宝归属与图片换绑。
     *
     * <p>**图片是整组替换**：{@code fileIds == null} 图片不动；{@code []} 全部删掉。
     * {@code postTime} 不传沿用原值；{@code childIds == null} 关联不动，传了整包替换。
     */
    public DiaryView update(long userId, long familyId, long diaryId, String title, String content,
                            List<Long> fileIds, Long postTime) {
        return update(userId, familyId, diaryId, title, content, fileIds, postTime, null);
    }

    public DiaryView update(long userId, long familyId, long diaryId, String title, String content,
                            List<Long> fileIds, Long postTime, DiaryLocation location) {
        return update(userId, familyId, diaryId, title, content, fileIds, postTime, location, null);
    }

    public DiaryView update(long userId, long familyId, long diaryId, String title, String content,
                            List<Long> fileIds, Long postTime, DiaryLocation location,
                            List<Long> childIds) {
        MemberView member = familyService.requireMember(familyId, userId, true);
        DiaryRow row = diaries.findRow(familyId, diaryId, userId)
                .orElseThrow(() -> BizException.notFound(4006, "日记不存在或已删除"));
        Diary diary = toAggregate(row);
        diary.assertEditableBy(userId);

        // null = 图片不动；[] = 全删（图片是整组状态，误清空的代价是九张图一起没）
        List<Long> nextImages = fileIds == null ? null : DiaryContent.normalizeFileIds(fileIds);
        // null = 关联不动；[] = 400（至少保留一个宝宝）
        List<Long> nextChildIds = childIds == null ? null : resolveChildIds(familyId, childIds);
        DiaryPlaceInput placeInput = placeInput(location);
        long now = clock.millis();

        DiaryEditDecision decision;
        if (nextImages == null && nextChildIds == null) {
            // 图与关联都不动：单条 UPDATE 自带原子性，不再外套事务；审核调用必须留在事务外
            decision = diary.edit(userId, title, content, null, postTime, placeInput, List.of(), now);
            if (!diaryRepository.saveEdit(familyId, diary, decision, now)) {
                throw BizException.notFound(4006, "日记不存在或已删除");
            }
        } else if (nextImages == null) {
            // 只改关联宝宝：内容更新与关联替换必须同一事务（主归属缓存列与关联表不能半改）
            decision = diary.edit(userId, title, content, null, postTime, placeInput, List.of(), now);
            DiaryEditDecision fixed = decision;
            tx.executeWithoutResult(status -> {
                if (!diaryRepository.saveEdit(familyId, diary, fixed, now)) {
                    throw BizException.notFound(4006, "日记不存在或已删除");
                }
                diaries.replaceChildren(familyId, diaryId, nextChildIds, now);
            });
        } else {
            // 换图要动三张表（diary / file_asset / diary_image）：当前图片清单在事务里读，
            // 避免两台设备同时编辑时后手拿过期清单解绑、漏掉前手刚加上的图
            DiaryEditDecision[] holder = new DiaryEditDecision[1];
            tx.executeWithoutResult(status -> {
                List<ImageRef> currentImages = files.listImages(diaryId);
                List<Long> currentIds = currentImages.stream().map(ImageRef::fileId).toList();
                DiaryEditDecision d = diary.edit(userId, title, content, nextImages, postTime,
                        placeInput, currentIds, now);
                holder[0] = d;
                if (!diaryRepository.saveEdit(familyId, diary, d, now)) {
                    throw BizException.notFound(4006, "日记不存在或已删除");
                }
                if (nextChildIds != null) {
                    diaries.replaceChildren(familyId, diaryId, nextChildIds, now);
                }
                replaceImages(userId, familyId, diaryId, currentImages, nextImages);
                diaries.updateImageCount(diaryId, nextImages.size(), now);
                // 换完图要重算聚合：被移走的那张如果是"未通过"的原因，不重算角标会一直挂着
                diaries.refreshAudit(diaryId, now);
            });
            decision = holder[0];
        }
        consumeEvents(diary);

        // 图没动就不重审：只捞还挂在待审的那些（新换上的图上传时就是 auditing）
        List<Long> pendingImages = files.listImages(diaryId).stream()
                .filter(image -> AUDIT_AUDITING.equals(image.auditStatus()))
                .map(ImageRef::fileId)
                .toList();
        String auditTitle = AUDIT_AUDITING.equals(decision.getTitleStatus())
                ? decision.getContent().getTitle() : null;
        String auditText = AUDIT_AUDITING.equals(decision.getTextStatus())
                ? decision.getContent().getText() : null;
        if (auditTitle != null || auditText != null || !pendingImages.isEmpty()) {
            auditDispatch.submitDiary(diaryId, userId, auditTitle, auditText, pendingImages);
        }
        // 返回最新状态：通过时别人已可见，审核中/驳回时只有自己看得到（前端据此显示角标）
        return detail(userId, familyId, diaryId);
    }

    /** 读模型行 → 聚合重建（清空事件，无写副作用）。 */
    private static Diary toAggregate(DiaryRow row) {
        DiaryContent content = new DiaryContent(row.title(), row.textContent());
        DiaryPlace place = row.locationName() == null ? null
                : new DiaryPlace(row.locationName(), row.locationAddress(),
                        row.locationLat(), row.locationLng());
        AuditSegments segments = new AuditSegments(row.titleAuditStatus(), row.titleAuditReason(),
                row.textAuditStatus(), row.textAuditReason(),
                row.manualAuditStatus(), row.manualAuditReason());
        return Diary.reconstruct(row.id(), row.familyId(), row.authorUserId(), content, place,
                row.postTime(), row.editCount(), row.imageCount(), segments, row.auditStatus());
    }

    /** 进程内同步消费聚合事件（当前只记日志；通知/审计仍由 AuditDispatcher 在其原时机触发）。 */
    private void consumeEvents(Diary diary) {
        for (DiaryEvent event : diary.drainEvents()) {
            log.debug("日记领域事件 {} diaryId={}", event.getClass().getSimpleName(), diary.getId());
        }
    }

    /**
     * 整组替换图片（编辑换图）。必须在调用方的事务里跑。
     *
     * <p>三件事一件都不能省：
     * <ol>
     *   <li><b>被移走的图要解绑</b>（{@code biz_id = NULL}）。留在原处它既不挂在任何日记上、
     *       也不会被孤儿清理选中，是一份永远占着磁盘又没人看得见的文件</li>
     *   <li><b>整组删了再写</b>，而不是逐张改 {@code sort_no}：唯一索引是
     *       {@code (diary_id, sort_no)}，两张图交换位置时前一条 UPDATE 就撞键了</li>
     *   <li><b>新图仍走 {@link #bindImage} 的 CAS</b>：不是自己传的、已被别的日记占用的，
     *       一律 1017 让整笔回滚——换图换到一半失败，留下的是一条图数对不上的记录</li>
     * </ol>
     *
     * <p>留下的图宽高直接抄 {@link ImageRef}（本来就是从同一个 {@code file_asset} 冗余来的），
     * 只有新图才去查一次。
     */
    private void replaceImages(long userId, long familyId, long diaryId,
                               List<ImageRef> current, List<Long> nextIds) {
        Set<Long> keep = new HashSet<>(nextIds);
        for (ImageRef image : current) {
            if (!keep.contains(image.fileId())) {
                files.detachFromDiary(diaryId, image.fileId());
            }
        }

        Map<Long, ImageRef> before = new HashMap<>(current.size());
        for (ImageRef image : current) {
            before.put(image.fileId(), image);
        }

        files.clearDiaryImages(diaryId);
        for (int i = 0; i < nextIds.size(); i++) {
            long fileId = nextIds.get(i);
            ImageRef kept = before.get(fileId);
            if (kept != null) {
                files.insertDiaryImage(diaryId, fileId, i, kept.width(), kept.height());
            } else {
                bindImage(userId, familyId, diaryId, fileId, i);
            }
        }
    }

    /**
     * 删除：日记进回收站，图片一起进去（07 §5.1）。
     *
     * <p>关键点是**日记与图片用同一个 {@code purgeAt}**。两边各算一次，就会出现
     * "日记还能恢复、图已经过期被删"——恢复出来一条图全裂的记录，而没有任何接口能修。
     *
     * <p>删除不碰磁盘：文件要留到 {@code purge_at} 到期，否则恢复回来的日记缺图。
     * 这些图也不会被孤儿清理误伤——孤儿清理的条件是 {@code biz_id IS NULL}。
     */
    public DeleteResult delete(long userId, long familyId, long diaryId) {
        MemberView member = familyService.requireMember(familyId, userId, true);
        DiaryRow row = diaries.findRow(familyId, diaryId, userId)
                .orElseThrow(() -> BizException.notFound(4006, "日记不存在或已删除"));
        if (!canModify(row.authorUserId(), member, userId)) {
            throw BizException.forbidden(3007, "没有删除这条记录的权限");
        }

        long now = clock.millis();
        int days = retentionDays();
        // 日记与图片共用同一个 purgeAt：两侧各算一次就会出现"日记能恢复、图已过期"
        long purgeAt = DiaryRecycleBin.purgeAt(now, days);
        Boolean deleted = tx.execute(status -> {
            if (!diaryRepository.softDelete(familyId, diaryId, userId, purgeAt, now)) {
                return false;
            }
            files.recycleForDiary(diaryId, purgeAt, now, userId);
            return true;
        });
        if (!Boolean.TRUE.equals(deleted)) {
            // CAS 失败：另一个请求刚删掉了
            throw BizException.notFound(4006, "日记不存在或已删除");
        }
        return new DeleteResult(diaryId, purgeAt, days);
    }

    /**
     * 最近删除（回收站）。
     *
     * <p>只读操作，不要求家庭 {@code writable}：冻结期的家庭也要能看自己删过什么。
     *
     * <p>可见范围与 {@code canRestore} 分开算：创建者能看到全部，但每条能不能恢复
     * 仍按"删除权限"逐条判——把判断结果放进响应，前端才不会渲染一个点一下就 403 的按钮。
     */
    public List<DeletedDiaryView> recentlyDeleted(long userId, long familyId,
                                                  Long cursorDeletedAt, Long cursorId, Integer limit) {
        MemberView member = familyService.requireMember(familyId, userId, false);
        int size = pageSize(limit);
        long now = clock.millis();
        return diaries.pageDeleted(familyId, userId, member.owner(),
                        cursorDeletedAt, cursorId, size, now)
                .stream()
                .map(row -> DeletedDiaryView.of(row, userId,
                        canModify(row.authorUserId(), member, userId), now))
                .toList();
    }

    /**
     * 恢复（07 §5.2）。
     *
     * <p>权限与删除<b>严格对称</b>：能删的人才能恢复。不对称的后果是"我删的，别人能悄悄恢复"，
     * 而删除本身是一次带意图的操作，撤销它的权利应当属于同一个集合。
     *
     * <p><b>不重新送审</b>：恢复的语义是"撤销删除"，不是"重新发布"。删除前停在
     * {@code auditing} 的记录恢复后依然等审核，删除前是 {@code reject} 的恢复后依然只有作者可见。
     * 顺手重审会让"恢复成功但立刻被驳回"变成一个返回 400 的成功操作。
     *
     * <p>纯图日记（没有标题也没有正文）如果图已经全被清理，恢复出来就是一条空记录——
     * 这时抛 {@code 3009} 并回滚，不留一条"点开什么都没有"的记录。
     */
    public RestoreResult restore(long userId, long familyId, long diaryId) {
        MemberView member = familyService.requireMember(familyId, userId, true);
        DeletedDiaryRow row = diaries.findDeletedRow(familyId, diaryId)
                .orElseThrow(() -> BizException.notFound(4006, "日记不存在或已被恢复"));
        if (!canModify(row.authorUserId(), member, userId)) {
            throw BizException.forbidden(3007, "没有恢复这条记录的权限");
        }
        // 待删除的宝宝只读：恢复会把一条活跃日记重新挂回那个孩子，
        // 与"期间不能发新日记"是同一个口子，不能只堵一边。
        // 多宝宝关联时只要还有任意一个非待删除的关联宝宝，恢复后仍有首页入口，就不拦。
        List<DiaryChildRef> links = diaries.listChildren(diaryId);
        boolean hasAvailableChild = links.isEmpty()
                ? !familyService.isChildPending(row.childId())
                : links.stream().anyMatch(link -> !familyService.isChildPending(link.id()));
        if (!hasAvailableChild) {
            throw BizException.forbidden(3020, "这个宝宝正在删除中，期间只能查看");
        }

        long now = clock.millis();
        // 到期与"还能恢复"是同一件事：列表里已经不显示它了，能走到这里说明前端拿的是旧数据
        DiaryRecycleBin.requireWithinPeriod(row.purgeAt(), now);

        RestoreResult result = tx.execute(status -> {
            if (!diaryRepository.restore(familyId, diaryId, row.deletedSeq(), now)) {
                // 并发的恢复请求抢先了，或者刚好过期
                throw BizException.conflict(5004, "这条记录已被恢复或已过期，请刷新后重试");
            }
            files.restoreForDiary(diaryId);
            List<Integer> missing = files.findPurgedSortNos(diaryId);
            // 纯图日记且图已全清理 → 3009（抛在事务里：日记行与图片恢复一起回滚，不留半条记录）
            DiaryRecycleBin.requireRestorableContent(row.title(), row.textContent(),
                    row.imageCount(), missing.size());
            return new RestoreResult(diaryId, missing, row.imageCount());
        });
        log.info("日记恢复 diaryId={} userId={} missingImages={}",
                diaryId, userId, result == null ? List.of() : result.missingImages());
        return result;
    }

    /**
     * 清空回收站（仅创建者）。
     *
     * <p><b>为什么只有创建者</b>：这个动作一次性永久删掉<b>全家</b>的记录——包括别人删的。
     * 家长能删自己的日记（{@code diary.delete.own}），但"把别人删的东西也一并烧掉"
     * 不在这个开关的授权范围里。前端按 {@code role === 'owner'} 渲染入口即可。
     *
     * <p><b>只把 {@code purge_at} 拉到此刻</b>，不在这里删盘：
     * 记录立刻从列表消失、恢复接口也立刻拒绝（它的 CAS 同样看 {@code purge_at > now}），
     * 语义上已经是"永久删除"。物理文件交给既有的清理任务——一次点击删几百张图，
     * 塞进请求线程只会换来一次超时，而清理任务本来就在做 CAS → 删盘 → 失败退回。
     *
     * <p>不动 {@code file_asset.status='normal'} 的图：那些属于还活着的日记。
     *
     * <p>用 {@link TransactionTemplate} 而不是 {@code @Transactional}：这个类全程编程式事务
     * （发布路径要在事务外做审核），混两种风格会让"到底哪一层在事务里"变成读代码时的固定负担。
     */
    public EmptyResult emptyRecycleBin(long userId, long familyId) {
        MemberView member = familyService.requireMember(familyId, userId, true);
        if (!member.owner()) {
            throw BizException.forbidden(3007, "只有家庭创建者可以清空回收站");
        }
        long now = clock.millis();
        EmptyResult result = tx.execute(status -> new EmptyResult(
                diaries.expireAllDeleted(familyId, now),
                files.expireRecycledOfFamily(familyId, now)));
        log.info("回收站清空 familyId={} by={} {}", familyId, userId, result);
        return result;
    }

    /**
     * 时间轴分页（游标，不用 OFFSET）。
     *
     * <p>{@code cursorTime}/{@code cursorId} 为 null 取第一页；返回不足 limit 条表示到底了。
     *
     * <p>{@code month}（{@code yyyy-MM}）/ {@code day}（{@code yyyy-MM-dd}）是"跳到某个月 / 某一天"的
     * 筛选，都是<b>本地时间</b>，按 {@code app.album.tz-offset-minutes} 换算——与相册同一口径，
     * 前端不要自己算时间戳边界。两个同时传是参数错误：静默选一个等于把另一个吞掉。
     */
    public List<DiaryCard> timeline(long userId, long familyId, long childId,
                                    String month, String day,
                                    Long cursorTime, Long cursorId, Integer limit) {
        familyService.requireMember(familyId, userId, false);
        familyService.requireChild(familyId, childId);

        boolean hasMonth = month != null && !month.isBlank();
        boolean hasDay = day != null && !day.isBlank();
        if (hasMonth && hasDay) {
            throw BizException.badRequest(1000, "month 和 day 只能传一个");
        }
        Long from = null;
        Long to = null;
        if (hasDay) {
            long[] bounds = DiaryPeriods.dayBounds(day, tzOffsetMinutes);
            from = bounds[0];
            to = bounds[1];
        } else if (hasMonth) {
            long[] bounds = DiaryPeriods.monthBounds(month, tzOffsetMinutes);
            from = bounds[0];
            to = bounds[1];
        }
        return diaries.pageTimeline(childId, userId, from, to, cursorTime, cursorId, pageSize(limit));
    }

    /**
     * 关键词搜索：标题或正文包含关键词。
     *
     * <p>可见性、排序、游标与时间轴完全一致（同一套 SQL 条件）：搜索不是另一套权限。
     * 关键词里的 {@code % _ \} 会转义后再拼 LIKE，否则输入一个 {@code %} 能匹配全部记录。
     */
    public List<DiaryCard> search(long userId, long familyId, long childId, String q,
                                  Long cursorTime, Long cursorId, Integer limit) {
        familyService.requireMember(familyId, userId, false);
        familyService.requireChild(familyId, childId);

        String keyword = q == null ? "" : q.trim();
        if (keyword.isEmpty()) {
            throw BizException.badRequest(1000, "请输入搜索关键词");
        }
        if (keyword.length() > MAX_SEARCH_KEYWORD) {
            throw BizException.badRequest(1000, "搜索关键词最多 " + MAX_SEARCH_KEYWORD + " 个字");
        }
        return diaries.searchTimeline(childId, userId, likeContains(keyword),
                cursorTime, cursorId, pageSize(limit));
    }

    /**
     * 归档日历：有记录的本地日 + 条数，倒序。
     *
     * <p>只返回有记录的日子：空日期在跳转弹层上点进去是白屏。条数必须由服务端算，
     * 且与时间轴的可见性同源（作者可见自己的审核中记录也要算进去）。
     */
    public List<DiaryCalendarDay> calendar(long userId, long familyId, long childId) {
        familyService.requireMember(familyId, userId, false);
        familyService.requireChild(familyId, childId);
        return diaries.calendar(childId, userId, tzOffsetMinutes);
    }

    /**
     * 历史上的今天：同月同日的记录，按时间倒序，最多 {@value #ON_THIS_DAY_LIMIT} 条。
     *
     * <p><b>不传 {@code diaryId}</b>：锚点是本地"今天"的月日，只取 {@code post_time < 今天 00:00}
     * 的往年同日记录。今天的记录是时间轴上的最新内容，不该在"那年今日"里再出现一次。
     * 没有往年同日记录时返回空数组，不是错误。
     *
     * <p><b>传 {@code diaryId}</b>（日记详情「历史上的这一天」入口）：锚点换成那条日记自己的
     * {@code postTime} 的本地月日，同一宝宝、同月同日，并排除它自己；同样只取今天 00:00 以前的
     * 记录。可见性复用 {@code findRow} 的同一套条件：看不到当前这条（4006）就拿不到锚点，
     * 也就不会泄露同月日的其他记录。
     */
    public List<DiaryCard> onThisDay(long userId, long familyId, long childId, Long diaryId) {
        familyService.requireMember(familyId, userId, false);
        familyService.requireChild(familyId, childId);

        DiaryPeriods.Today today = DiaryPeriods.today(tzOffsetMinutes, clock.millis());
        String monthDay = today.getMonthDay();
        Long excludeDiaryId = null;
        if (diaryId != null) {
            DiaryRow row = diaries.findRow(familyId, diaryId, userId)
                    .orElseThrow(() -> BizException.notFound(4006, "日记不存在或已删除"));
            // 多宝宝关联：只要这条日记关联了指定宝宝就允许作锚点（不要求它是主归属）
            if (!diaries.isLinked(diaryId, childId)) {
                throw BizException.badRequest(1000, "这条日记不属于指定宝宝");
            }
            monthDay = DiaryPeriods.monthDayOf(row.postTime(), tzOffsetMinutes);
            excludeDiaryId = diaryId;
        }
        return diaries.onThisDay(childId, userId, monthDay, today.getTodayStart(), excludeDiaryId,
                tzOffsetMinutes, ON_THIS_DAY_LIMIT);
    }

    /** 把关键词转成"包含"型 LIKE 模式，转义 {@code \ % _} 本身（配合 SQL 的 ESCAPE '\'）。 */
    private static String likeContains(String keyword) {
        String escaped = keyword.replace("\\", "\\\\")
                .replace("%", "\\%")
                .replace("_", "\\_");
        return "%" + escaped + "%";
    }

    /**
     * 能编辑 = 本人 + 不在审核中 + 家庭可写。
     *
     * <p>驳回的可以改——这正是"驳回后重提"的入口，不能顺手关掉。
     * 冻结家庭（frozen）只读：写接口会 3012，这里提前把按钮关掉，别让用户点了才被告知。
     */
    private static boolean canEdit(DiaryRow row, MemberView member, long userId) {
        return DiaryAccessPolicy.canEdit(row.authorUserId(), userId, actorOf(member),
                DiaryAuditStatus.isAuditing(row.auditStatus()));
    }

    /** 读模型成员 → 领域操作者最小视图（权限规则只认这个值对象）。 */
    private static MemberActor actorOf(MemberView member) {
        return new MemberActor(member.id(), member.userId(), member.role(), member.owner(),
                member.active());
    }

    /**
     * 能删/能恢复 = 家庭可写 + （本人走 {@code diary.delete.own} 开关，或创建者直接过，07 §2.3）。
     *
     * <p>恢复复用这一条：权限与删除严格对称（07 §5.2）。这也是"最近删除"列表里
     * {@code canRestore} 的来源，两处共用一个方法，不各写一遍。
     */
    private boolean canModify(long authorUserId, MemberView member, long userId) {
        return DiaryAccessPolicy.canModify(authorUserId, userId, actorOf(member),
                familyService.switchAllows(member.familyId(), member, "diary.delete.own"));
    }

    /** 分页大小：0/负数取默认，超过硬上限截断（防 pageSize=999999 扫库）。 */
    private static int pageSize(Integer limit) {
        return limit == null || limit <= 0 ? DEFAULT_PAGE_SIZE : Math.min(limit, MAX_PAGE_SIZE);
    }

    /** 回收站保留天数。配置写坏不是"报错"的理由：退回默认值并记一条日志；下限 7 天在领域层。 */
    private int retentionDays() {
        String raw = config.value(KEY_RETENTION_DAYS);
        Integer days = null;
        if (raw != null && !raw.isBlank()) {
            try {
                days = Integer.parseInt(raw.trim());
            } catch (NumberFormatException ex) {
                log.warn("配置 {} 不是整数：{}，使用默认值 {}", KEY_RETENTION_DAYS, raw,
                        DiaryRecycleBin.DEFAULT_RETENTION_DAYS);
            }
        }
        return DiaryRecycleBin.retentionDays(days);
    }

    /** 事务内用来"主动回滚"的信号：同一个 requestId 在这笔提交之前已被写入。 */
    private static final class DuplicateRequestException extends RuntimeException {

        private final transient String requestId;

        DuplicateRequestException(String requestId) {
            super("duplicate requestId: " + requestId, null, false, false);
            this.requestId = requestId;
        }
    }

    /** 空/空白视为"没传"（不做幂等）；格式非法直接 400，不要静默降级。 */
    private static String normalizeRequestId(String requestId) {
        if (requestId == null || requestId.isBlank()) {
            return null;
        }
        String value = requestId.trim();
        if (!REQUEST_ID.matcher(value).matches()) {
            throw BizException.badRequest(1013, "requestId 需为 8-64 位字母、数字、下划线或横线");
        }
        return value;
    }

    private Optional<Long> findIdempotent(long userId, String idemKey) {
        return idempotency.findResult(userId, idemKey, clock.millis())
                .flatMap(DiaryService::parseDiaryId);
    }

    private static Optional<Long> parseDiaryId(String result) {
        try {
            return Optional.of(Long.parseLong(result.trim()));
        } catch (NumberFormatException ex) {
            log.warn("幂等记录的结果不是 diaryId：{}", result);
            return Optional.empty();
        }
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
