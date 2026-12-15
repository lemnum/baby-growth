package io.github.lemnum.growth.infrastructure.storage;

import io.github.lemnum.growth.application.port.FileStoragePort;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.time.LocalDate;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 本地磁盘存储：{@code {root}/yyyy/MM/{uuid}.{ext}}。
 *
 * <p>为什么不按业务分目录（{@code diary/2026/...}）：文件先于业务存在（上传时还不知道要挂到哪条日记），
 * 按业务分就得在上传后再搬一次文件，搬失败就是两个地方各有一半。
 *
 * <p>按年月分目录是为了让单个目录的条目数可控——几十万文件挤在一个目录里，{@code ls} 都能卡死。
 */
@Component
public class LocalFileStorage implements FileStoragePort {

    private static final Logger log = LoggerFactory.getLogger(LocalFileStorage.class);

    private final Path root;

    public LocalFileStorage(@Value("${app.file.root:./data/files}") String root) {
        // toAbsolutePath + normalize：后面所有路径都要跟它比 startsWith，不规范化会被 ".." 绕过
        this.root = Paths.get(root).toAbsolutePath().normalize();
        log.info("本地文件存储根目录 {}", this.root);
    }

    /** 根目录（已规范化）。WebConfig 用它挂 {@code /files/**} 的静态映射。 */
    public Path root() {
        return root;
    }

    @Override
    public String store(byte[] content, String extension) {
        LocalDate today = LocalDate.now();
        // 文件名用随机 UUID，不用序号/时间戳：路径即能力（无法猜测才能当静态资源直出），
        // 序号可枚举等于把整个家庭的照片目录公开
        String relative = String.format("%04d/%02d/%s.%s",
                today.getYear(), today.getMonthValue(),
                UUID.randomUUID().toString().replace("-", ""), extension);
        Path target = resolveSafely(relative);
        try {
            Files.createDirectories(target.getParent());
            Files.write(target, content, StandardOpenOption.CREATE_NEW);
            return relative;
        } catch (IOException ex) {
            throw new UncheckedIOException("写文件失败 " + relative, ex);
        }
    }

    @Override
    public byte[] read(String relativePath) {
        Path target = resolveSafely(relativePath);
        try {
            return Files.readAllBytes(target);
        } catch (IOException ex) {
            throw new UncheckedIOException("读文件失败 " + relativePath, ex);
        }
    }

    @Override
    public boolean delete(String relativePath) {
        Path target = resolveSafely(relativePath);
        try {
            return Files.deleteIfExists(target);
        } catch (IOException ex) {
            throw new UncheckedIOException("删文件失败 " + relativePath, ex);
        }
    }

    /**
     * 只允许落在根目录下。
     *
     * <p>正常调用方传的是自己生成的相对路径，但这个方法将来会被补偿任务/迁移脚本调用，
     * 那时传进来的可能是库里的旧值（含 {@code ../../etc/passwd}）。在这里挡一次比在每个调用方挡便宜。
     */
    private Path resolveSafely(String relativePath) {
        Path target = root.resolve(relativePath).normalize();
        if (!target.startsWith(root)) {
            throw new IllegalArgumentException("路径越界 " + relativePath);
        }
        return target;
    }
}
