package com.babygrowth.application.file;

import com.babygrowth.application.error.BizException;
import com.babygrowth.application.family.FamilyService;
import com.babygrowth.application.model.Views.MemberView;
import com.babygrowth.application.audit.AuditSubjectResolver;
import com.babygrowth.application.port.AuditPort;
import com.babygrowth.application.port.FileStoragePort;
import com.babygrowth.application.port.FileStore;
import com.babygrowth.application.port.ImageProbe;
import java.time.Clock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * 图片上传用例：校验 → 嗅探 → 审核 → 落盘 → 记资产行。
 *
 * <p>顺序不能换，两个理由都跟"别留垃圾"有关：
 * <ol>
 *   <li><b>先审核再落盘</b>：驳回的图根本没写过盘，也就不用补偿删除（删文件失败是另一个坑）</li>
 *   <li><b>先鉴权再收文件</b>：{@code requireMember} 放在最前面，否则任何人都能拿这个接口当免费图床</li>
 * </ol>
 *
 * <p><b>为什么不用 {@code @Transactional}</b>：写盘是 IO，放进事务里等于握着 SQLite 的写锁做磁盘操作；
 * 而且这里只有一条 INSERT，单语句本身就原子。落盘成功但插库失败时会留下一个孤儿文件，
 * 交给"24h 未绑定清理"兜底（本期未做，见 docs/api/README.md §7）。
 */
@Service
public class FileService {

    private static final Logger log = LoggerFactory.getLogger(FileService.class);

    /** 站内 URL 前缀。存储层只认相对路径，拼 URL 是接口层的事，这里集中一处。 */
    public static final String URL_PREFIX = "/files/";

    private final FileStore files;
    private final FileStoragePort storage;
    private final ImageProbe probe;
    private final AuditPort audit;
    private final AuditSubjectResolver auditSubject;
    private final FamilyService familyService;
    private final Clock clock;
    private final long maxBytes;

    public FileService(FileStore files, FileStoragePort storage, ImageProbe probe, AuditPort audit,
                       AuditSubjectResolver auditSubject, FamilyService familyService, Clock clock,
                       @Value("${app.file.max-bytes:10485760}") long maxBytes) {
        this.files = files;
        this.storage = storage;
        this.probe = probe;
        this.audit = audit;
        this.auditSubject = auditSubject;
        this.familyService = familyService;
        this.clock = clock;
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
     */
    public UploadedImage upload(long userId, long familyId, byte[] content) {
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

        AuditPort.Result verdict = audit.judgeImage(content, detected.mime(),
                auditSubject.openidOf(userId));
        if (verdict.verdict() == AuditPort.Verdict.REJECT) {
            // 还没落盘，不需要删文件
            throw BizException.badRequest(1014, verdict.reason() == null
                    ? "这张图片不符合要求，请更换一张" : verdict.reason());
        }
        if (verdict.verdict() == AuditPort.Verdict.PENDING) {
            log.warn("图片审核未出结果，按通过处理（上传接口没有待审态） mime={}", detected.mime());
        }

        String path = storage.store(content, detected.extension());
        String url = URL_PREFIX + path;
        long now = clock.millis();
        try {
            long fileId = files.insertAsset(familyId, path, url, content.length, detected.mime(),
                    dim.width(), dim.height(), userId, now);
            log.info("图片上传 fileId={} familyId={} uploader={} size={} mime={}",
                    fileId, familyId, userId, content.length, detected.mime());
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
