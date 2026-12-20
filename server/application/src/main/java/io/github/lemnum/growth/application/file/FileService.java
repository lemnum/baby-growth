package io.github.lemnum.growth.application.file;

import io.github.lemnum.growth.application.audit.ProfileImageAudit;
import io.github.lemnum.growth.application.error.BizException;
import io.github.lemnum.growth.application.family.FamilyService;
import io.github.lemnum.growth.application.model.Views.MemberView;
import io.github.lemnum.growth.application.port.FileStoragePort;
import io.github.lemnum.growth.application.port.FileStore;
import io.github.lemnum.growth.application.port.ImageProbe;
import java.time.Clock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * 图片上传用例：校验 → 嗅探 → 落盘 → 记资产行。
 *
 * <p><b>审核时机由用途决定</b>：{@link ImagePurpose#DIARY} 的图上传不审——编辑阶段反复选删，
 * 上传即审等于为最终没发出去的照片付费，发布时走 {@code AuditDispatcher} 异步审；
 * {@link ImagePurpose#PROFILE} 的图（头像/背景/封面）存进去全家立刻可见，没有"仅作者可见"的
 * 中间态，因此在<b>落盘之前</b>走 {@code ProfileImageAudit} 同步审，非 PASS 连盘都不写。
 *
 * <p>顺序不能换，两个理由都跟"别留垃圾"有关：
 * <ol>
 *   <li><b>先鉴权再收文件</b>：{@code requireMember} 放在最前面，否则任何人都能拿这个接口当免费图床</li>
 *   <li><b>先嗅探再落盘</b>：格式不对的字节一个都不写，省掉补偿删除这类容易出错的动作</li>
 * </ol>
 *
 * <p><b>为什么不用 {@code @Transactional}</b>：写盘是 IO，放进事务里等于握着 SQLite 的写锁做磁盘操作；
 * 而且这里只有一条 INSERT，单语句本身就原子。落盘成功但插库失败时会留下一个孤儿文件，
 * 交给"24h 未绑定清理"兜底。
 */
@Service
public class FileService {

    private static final Logger log = LoggerFactory.getLogger(FileService.class);

    /** 站内 URL 前缀。存储层只认相对路径，拼 URL 是接口层的事，这里集中一处。 */
    public static final String URL_PREFIX = "/files/";

    private final FileStore files;
    private final FileStoragePort storage;
    private final ImageProbe probe;
    private final FamilyService familyService;
    private final Clock clock;
    private final ImageVariantService variants;
    private final ProfileImageAudit profileAudit;
    private final long maxBytes;

    public FileService(FileStore files, FileStoragePort storage, ImageProbe probe,
                       FamilyService familyService, Clock clock, ImageVariantService variants,
                       ProfileImageAudit profileAudit,
                       @Value("${app.file.max-bytes:20971520}") long maxBytes) {
        this.files = files;
        this.storage = storage;
        this.probe = probe;
        this.familyService = familyService;
        this.clock = clock;
        this.variants = variants;
        this.profileAudit = profileAudit;
        this.maxBytes = maxBytes;
    }

    /** 上传结果：客户端拿 {@code fileId} 去发日记，拿 {@code url} 做本地预览。 */
    public record UploadedImage(long fileId, String url, int width, int height, long size, String mime) {
    }

    /**
     * 上传一张图。
     *
     * <p>一次请求一张：{@code wx.uploadFile} 本来就一次一个文件，做成批量只会让
     * "第 3 张失败"变成"整批重传"，用户已经等过一次了。
     *
     * @param familyId 图片归属家庭。进路径是为了让"这个文件属于谁家"在上传时就定下来，
     *                 发布时才能校验"不能拿别人家的图"
     * @param purpose  用途决定审核时机：日记图上传不审、档案图上传时同步审（非 PASS 不落盘）
     */
    public UploadedImage upload(long userId, long familyId, byte[] content, ImagePurpose purpose) {
        // 冻结家庭不能传：写操作一律 3012，和发日记一致
        MemberView member = familyService.requireMember(familyId, userId, true);
        if (!familyService.switchAllows(familyId, member, "diary.post")) {
            // 没发日记权限的人也不需要上传能力，否则就是个匿名图床
            throw BizException.forbidden(3007, "创建者已关闭发日记权限");
        }

        if (content == null || content.length == 0) {
            throw BizException.badRequest(1000, "没有收到图片文件");
        }
        if (content.length > maxBytes) {
            throw BizException.badRequest(1016, "单张图片不能超过 " + (maxBytes / 1024 / 1024) + "MB");
        }

        ImageType.Detected detected = ImageType.sniff(content)
                .orElseThrow(() -> BizException.badRequest(1015, "只支持 JPG / PNG / WebP / HEIC 格式的图片"));

        ImageProbe.Dim dim = probe.probe(content);
        if (dim.width() == 0 || dim.height() == 0) {
            // WebP/HEIC 在 JDK 里读不出尺寸：如实记 0，让前端按图片实际比例自适应。
            // 不要在这里编一个 4:3 —— 编出来的值会一路传到瀑布流排版里，错得很难发现
            log.debug("图片尺寸读取失败，按未知处理 mime={} size={}", detected.mime(), content.length);
        }

        // 档案图（头像/背景/封面）存进去立刻全家可见，没有"仅作者可见"的审核中间态，
        // 必须在写盘之前拿到 PASS。注意放在 store() 之前——非 PASS 直接抛，盘上一个字节都不写；
        // 日记图则保持上传不审，发布时由 AuditDispatcher 异步处理。
        if (purpose == ImagePurpose.PROFILE) {
            profileAudit.requirePass(userId, content, detected.mime());
        }

        String path = storage.store(content, detected.extension());
        String url = URL_PREFIX + path;
        long now = clock.millis();
        try {
            long fileId = files.insertAsset(familyId, path, url, content.length, detected.mime(),
                    dim.width(), dim.height(), userId, now);
            log.info("图片上传 fileId={} familyId={} uploader={} size={} mime={}",
                    fileId, familyId, userId, content.length, detected.mime());
            // 两档副本异步生成：这里只投递，不等待。队列满就跳过，补生成任务会兜住
            variants.schedule(fileId);
            return new UploadedImage(fileId, url, dim.width(), dim.height(), content.length, detected.mime());
        } catch (RuntimeException ex) {
            // 插库失败就把刚写的文件删掉，否则每次数据库抖动都留下一份永远不会被引用的垃圾
            deleteQuietly(path);
            throw ex;
        }
    }

    /** 删除时不抛：补偿删除失败只值得一条日志，不该覆盖真正的原因（插库异常）。 */
    private void deleteQuietly(String path) {
        try {
            storage.delete(path);
        } catch (RuntimeException ex) {
            log.warn("补偿删除文件失败 path={}", path, ex);
        }
    }
}
