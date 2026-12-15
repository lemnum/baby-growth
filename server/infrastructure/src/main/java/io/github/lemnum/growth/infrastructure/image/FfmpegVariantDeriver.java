package io.github.lemnum.growth.infrastructure.image;

import io.github.lemnum.growth.application.port.ImageVariantPort;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 用 ffmpeg 生成两档展示副本。
 *
 * <p>一次命令出两个文件，但<b>是两次解码</b>：每个输出有独立的 filter graph，ffmpeg 不会
 * 自动复用解码结果（要复用得写 {@code filter_complex split}）。9 张图多解一次 2000px 的图，
 * 几十毫秒的事，换来的是命令里没有那些多一层引号和转义的 filter_complex——那种写法出错时
 * 报的是一句看不懂的 "Invalid argument"，排查成本远高于省下的 CPU。
 *
 * <p>缩放用 {@code min(长边, 原宽)}：不做放大。一张 300px 的老图被放大到 400px 只会更糊，
 * 却要多占一份存储。
 *
 * <p>HEIC 不直接进 ffmpeg：它得先经 libheif 拼好网格、转正方向（{@link HeifPreDecoder}），
 * 否则会拿到一个 512×512 的 tile 或一张躺着的照片。
 */
@Component
public class FfmpegVariantDeriver implements ImageVariantPort {

    private static final Logger log = LoggerFactory.getLogger(FfmpegVariantDeriver.class);

    /** 缩略图长边：列表、相册宫格、编辑态宫格。 */
    private static final int THUMB_EDGE = 400;
    /** 预览图长边：详情页单图与九宫格、全屏浏览。 */
    private static final int PREVIEW_EDGE = 1280;

    /** stderr 只留最后这么多字符进数据库/日志，ffmpeg 的报错动辄一整屏。 */
    private static final int STDERR_TAIL = 800;

    private final Path root;
    private final Path tmp;
    private final String binary;
    private final long timeoutMillis;
    private final HeifPreDecoder heif;
    /**
     * ffmpeg 在不在。构造时探一次，之后不再探。
     *
     * <p>开发机（Windows）通常没装，测试环境也可能没有。这种情况下每张图都 fork 一次、
     * 失败一次、日志刷一屏，还不如一开始就认命：所有 derive 直接抛，任务按失败计数，
     * 次数到上限后自然不再重试。
     */
    private final boolean available;

    public FfmpegVariantDeriver(@Value("${app.file.root:./data/files}") String root,
                                @Value("${app.file.tmp:./data/tmp}") String tmp,
                                @Value("${app.image.ffmpeg:ffmpeg}") String binary,
                                @Value("${app.image.timeout-ms:8000}") long timeoutMillis,
                                HeifPreDecoder heif) {
        this.root = Paths.get(root).toAbsolutePath().normalize();
        this.tmp = Paths.get(tmp).toAbsolutePath().normalize();
        this.binary = binary;
        this.timeoutMillis = timeoutMillis;
        this.heif = heif;
        this.available = probe();
        if (!available) {
            log.warn("找不到可用的 ffmpeg（{}），展示副本将不会生成；列表与详情会回退到原图", binary);
        }
    }

    @Override
    public Derived derive(String sourcePath) {
        requireAvailable();
        Path source = root.resolve(sourcePath).normalize();
        if (!source.startsWith(root) || !Files.isReadable(source)) {
            throw new IllegalStateException("原图不存在或不可读 " + sourcePath);
        }

        // 临时文件名带时间戳 + 短随机串：两个任务并发时不会撞名，出问题时也能按时间对日志
        String token = System.currentTimeMillis() + "-" + UUID.randomUUID().toString().substring(0, 8);
        String thumbFinal = relativeName("thumb");
        String previewFinal = relativeName("preview");
        String thumbName = token + ".thumb.jpg";
        String previewName = token + ".preview.jpg";
        Path thumbTmp = tmp.resolve(thumbName);
        Path previewTmp = tmp.resolve(previewName);
        Path errFile = tmp.resolve(token + ".err");
        HeifPreDecoder.Result preDecoded = null;

        try {
            Files.createDirectories(tmp);
            // HEIC 要先经 libheif 拼好网格、转正方向，再交给 ffmpeg 缩放；
            // 其它格式（以及没装 heif-convert 的机器）拿到的就是原文件
            preDecoded = heif.preDecode(source, tmp, token).orElse(null);
            Path input = preDecoded == null ? source : preDecoded.chosen();
            List<String> command = List.of(
                    binary, "-hide_banner", "-nostdin", "-loglevel", "error", "-y",
                    "-threads", "1",
                    "-i", input.toString(),
                    // 0:v:0 而不是 0:v：HEIC 是容器，一个文件里放着主图、缩略图、alpha 通道
                    // 等好几个视频流（iPhone 直出就是如此）。-map 0:v 会把这些流全映进同一个
                    // jpg 输出，image2 直接报 "Cannot write more than one file with the same
                    // name" 并以非 0 退出——宁可只取第一条（主图），也不要把 jpg/png 从
                    // "能转"变成"看格式运气"。参见 docs/dev/ffmpeg.md
                    "-map", "0:v:0", "-vf", "scale=min(" + PREVIEW_EDGE + "\\,iw):-2",
                    "-q:v", "4", previewTmp.toString(),
                    "-map", "0:v:0", "-vf", "scale=min(" + THUMB_EDGE + "\\,iw):-2",
                    "-q:v", "5", thumbTmp.toString());

            ProcessBuilder pb = new ProcessBuilder(command);
            // 输出全部丢弃，只把 stderr 落到文件：进程失败时我们只要最后几行，
            // 而把 stderr 接成管道又不读，缓冲区满会直接把 ffmpeg 卡死
            pb.redirectOutput(ProcessBuilder.Redirect.DISCARD);
            pb.redirectError(errFile.toFile());

            Process process = pb.start();
            if (!process.waitFor(timeoutMillis, TimeUnit.MILLISECONDS)) {
                process.destroyForcibly();
                process.waitFor(2, TimeUnit.SECONDS);
                throw new IllegalStateException("ffmpeg 超时（" + timeoutMillis + "ms）");
            }
            if (process.exitValue() != 0) {
                throw new IllegalStateException("ffmpeg 失败：exit=" + process.exitValue()
                        + " " + tail(errFile));
            }
            // size() 在文件不存在时抛 NoSuchFileException，被下面的 catch(IOException) 接住：
            // "退出码 0 但没产出" 也是失败，不能当成生成成功
            if (Files.size(thumbTmp) == 0 || Files.size(previewTmp) == 0) {
                throw new IllegalStateException("ffmpeg 没有产出文件");
            }
            return new Derived(thumbTmp.toString(), thumbFinal,
                    previewTmp.toString(), previewFinal);
        } catch (IOException ex) {
            deleteQuietly(thumbTmp);
            deleteQuietly(previewTmp);
            throw new UncheckedIOException("生成展示副本失败 " + sourcePath, ex);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            deleteQuietly(thumbTmp);
            deleteQuietly(previewTmp);
            throw new IllegalStateException("生成展示副本被中断");
        } catch (RuntimeException ex) {
            deleteQuietly(thumbTmp);
            deleteQuietly(previewTmp);
            throw ex;
        } finally {
            deleteQuietly(errFile);
            // 预解码出来的中间 JPEG 是一次性的：留着会让每小时清理的指标里多一堆"正常残留"
            if (preDecoded != null) {
                preDecoded.all().forEach(FfmpegVariantDeriver::deleteQuietly);
            }
        }
    }

    @Override
    public void adopt(Derived derived) {
        moveIntoPlace(derived.thumbTemp(), derived.thumbPath());
        try {
            moveIntoPlace(derived.previewTemp(), derived.previewPath());
        } catch (RuntimeException ex) {
            // 两档只搬成了一半：库里马上会被清空，这张缩略图已经落在正式目录、没有任何
            // 记录指向它，不删掉就是永久占盘的孤儿（tmp 清理不会去扫正式目录）
            deleteQuietly(root.resolve(derived.thumbPath()));
            throw ex;
        }
    }

    @Override
    public void discard(Derived derived) {
        deleteQuietly(Paths.get(derived.thumbTemp()));
        deleteQuietly(Paths.get(derived.previewTemp()));
    }

    @Override
    public int cleanTemp(long olderThanMillis) {
        if (!Files.isDirectory(tmp)) {
            return 0;
        }
        long cutoff = System.currentTimeMillis() - olderThanMillis;
        int removed = 0;
        try (Stream<Path> files = Files.list(tmp)) {
            for (Path path : files.toList()) {
                try {
                    if (Files.isRegularFile(path) && Files.getLastModifiedTime(path).toMillis() < cutoff) {
                        if (Files.deleteIfExists(path)) {
                            removed++;
                        }
                    }
                } catch (IOException ex) {
                    // 单个文件删不掉不值得中断整轮：下一小时还会再来
                    log.warn("清临时文件失败 path={}", path, ex);
                }
            }
        } catch (IOException ex) {
            log.warn("扫临时目录失败 dir={}", tmp, ex);
        }
        return removed;
    }

    private void moveIntoPlace(String tempFile, String relativePath) {
        Path target = root.resolve(relativePath).normalize();
        if (!target.startsWith(root)) {
            throw new IllegalArgumentException("路径越界 " + relativePath);
        }
        try {
            Files.createDirectories(target.getParent());
            // 同盘 rename，原子；跨盘时 JDK 会退化成 copy + delete
            Files.move(Paths.get(tempFile), target, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException ex) {
            throw new UncheckedIOException("搬文件失败 " + relativePath, ex);
        }
    }

    private String relativeName(String suffix) {
        LocalDate today = LocalDate.now();
        return String.format("%04d/%02d/%s.%s.jpg",
                today.getYear(), today.getMonthValue(),
                UUID.randomUUID().toString().replace("-", ""), suffix);
    }

    private boolean probe() {
        try {
            Process process = new ProcessBuilder(binary, "-version")
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .redirectError(ProcessBuilder.Redirect.DISCARD)
                    .start();
            return process.waitFor(3, TimeUnit.SECONDS) && process.exitValue() == 0;
        } catch (IOException ex) {
            return false;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private void requireAvailable() {
        if (!available) {
            throw new IllegalStateException("ffmpeg 不可用（" + binary + "）");
        }
    }

    private static String tail(Path file) {
        try {
            if (!Files.isReadable(file)) {
                return "";
            }
            String text = Files.readString(file, StandardCharsets.UTF_8);
            return text.length() > STDERR_TAIL ? text.substring(text.length() - STDERR_TAIL) : text;
        } catch (IOException ex) {
            return "";
        }
    }

    private static void deleteQuietly(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException ex) {
            // 临时文件的删除失败只值得一条日志，不该盖掉真正的原因
            log.debug("删临时文件失败 path={}", path, ex);
        }
    }
}
