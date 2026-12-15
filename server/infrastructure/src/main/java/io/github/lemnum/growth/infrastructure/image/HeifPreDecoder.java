package io.github.lemnum.growth.infrastructure.image;

import io.github.lemnum.growth.application.file.ImageType;
import io.github.lemnum.growth.application.port.ImageProbe;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 把 HEIC 先解成一张普通 JPEG，再交给 ffmpeg 缩放。
 *
 * <h2>为什么 HEIC 不能直接丢给 ffmpeg</h2>
 * ffmpeg 是把 HEIF 当 mov 容器读的，只认"流"，不认两个关键的东西：
 * <ul>
 *   <li><b>网格（grid）</b>：iPhone 的一张 4032×3024 照片在文件里是几十个 512×512 的独立
 *       tile，主图是一个不含像素的 grid 项。ffmpeg 7.1 会安静地把第一个 tile 交出来——
 *       一张 512×512 的缩略图，看起来"转换成功了"，其实是原图的左上角。</li>
 *   <li><b>旋转（irot）</b>：竖拍照片的像素是横着存的，方向挂在 irot 属性上。
 *       ffmpeg 7.1 和 9.1 都不读它（实测：C008 的 irot=90，输出仍是 1280×720），
 *       于是竖着拍的照片会躺着出现在列表里。</li>
 * </ul>
 * libheif 是 HEIF 的参考实现（Apple 之外最认这个格式的库），这两件事它都做对。
 * 所以 HEIC 走一条单独的路：先 {@code heif-convert} 解成 JPEG，之后 ffmpeg 只做缩图。
 *
 * <h2>为什么还要"挑最大的一张"</h2>
 * {@code heif-convert} 会把文件里所有顶层图像都写出来：主图、tile、缩略图各一个文件，
 * 名字是 {@code x.jpg}、{@code x-1.jpg}、{@code x-2.jpg}…，而且**主图不一定排第一**。
 * 拼好的网格是其中面积最大的那张（tile 和缩略图都更小），所以按面积挑；面积相同按文件名，
 * 保证同样输入每次挑到同一张——不然测试会飘。
 *
 * <h2>没装这个工具的时候</h2>
 * 开发机（Windows）通常没有 {@code heif-convert}，此时直接交给 ffmpeg：JPG/PNG/WebP
 * 不受影响，HEIC 能出图但可能缺块或躺倒——比"整张失败"好，且不至于让开发环境跑不起来。
 */
@Component
public class HeifPreDecoder {

    private static final Logger log = LoggerFactory.getLogger(HeifPreDecoder.class);

    /** 中间 JPEG 的质量：后面还要再编码两档，这里别先掉一次画质。 */
    private static final String INTERMEDIATE_QUALITY = "92";

    private static final int STDERR_TAIL = 400;

    /** 嗅探只需要文件头，读这么多字节够了（HEIC 的魔数在 0-11）。 */
    private static final int HEAD_BYTES = 32;

    private final String binary;
    private final long timeoutMillis;
    private final ImageProbe probe;

    /** 工具在不在。构造时探一次，之后不再探。 */
    private final boolean available;

    public HeifPreDecoder(@Value("${app.image.heif:heif-convert}") String binary,
                          @Value("${app.image.timeout-ms:8000}") long timeoutMillis,
                          ImageProbe probe) {
        this.binary = binary;
        this.timeoutMillis = timeoutMillis;
        this.probe = probe;
        this.available = probeBinary();
        if (available) {
            log.info("HEIC 预处理用 {}", binary);
        } else {
            log.debug("没有可用的 {}，HEIC 将直接交给 ffmpeg（可能缺块或方向不对）", binary);
        }
    }

    public boolean available() {
        return available;
    }

    /**
     * 如果这张图是 HEIC 且本机有 heif-convert，就解成 JPEG。
     *
     * @return 空 = 不需要预处理（不是 HEIC，或没有工具），调用方直接把原文件喂给 ffmpeg；
     *         失败会抛异常，<b>不会</b>悄悄退回直连 ffmpeg——那样会得到一张"看起来成功"的
     *         缺块图，比失败更难发现
     */
    public Optional<Result> preDecode(Path source, Path tmpDir, String token) {
        if (!available || !isHeic(source)) {
            return Optional.empty();
        }
        Path prefix = tmpDir.resolve(token + ".heif.jpg");
        Path errFile = tmpDir.resolve(token + ".heif.err");
        try {
            Files.createDirectories(tmpDir);
            Process process = new ProcessBuilder(
                    binary, "-q", INTERMEDIATE_QUALITY, source.toString(), prefix.toString())
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .redirectError(errFile.toFile())
                    .start();
            if (!process.waitFor(timeoutMillis, TimeUnit.MILLISECONDS)) {
                process.destroyForcibly();
                process.waitFor(2, TimeUnit.SECONDS);
                throw new IllegalStateException("heif-convert 超时（" + timeoutMillis + "ms）");
            }
            if (process.exitValue() != 0) {
                throw new IllegalStateException("heif-convert 失败：exit=" + process.exitValue()
                        + " " + tail(errFile));
            }
            List<Path> produced = listProduced(tmpDir, token, source);
            if (produced.isEmpty()) {
                throw new IllegalStateException("heif-convert 没有产出文件");
            }
            return Optional.of(new Result(pickLargest(produced), produced));
        } catch (IOException ex) {
            throw new UncheckedIOException("HEIC 预处理失败 " + source.getFileName(), ex);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("HEIC 预处理被中断");
        } finally {
            deleteQuietly(errFile);
        }
    }

    /**
     * 解出来的那张图。
     *
     * @param chosen 选中的主图（交给 ffmpeg）
     * @param all    这一次产出的所有文件，用完一起删
     */
    public record Result(Path chosen, List<Path> all) {
    }

    /**
     * 按面积挑最大的那张。
     *
     * <p>读不出来尺寸（极少数损坏的中间产物）时退回按文件大小，全失败就取第一个——
     * 总比抛异常强：真正解不开的图在前面就已经失败了。
     *
     * <p>包内可见是为了单测能直接喂几个文件进来验选择规则，不必真跑 heif-convert。
     */
    Path pickLargest(List<Path> candidates) {
        List<Path> sorted = new ArrayList<>(candidates);
        sorted.sort(Comparator
                .comparingLong(this::areaOf).reversed()
                .thenComparing(path -> path.getFileName().toString()));
        return sorted.get(0);
    }

    private long areaOf(Path path) {
        try {
            ImageProbe.Dim dim = probe.probe(Files.readAllBytes(path));
            if (dim.width() > 0 && dim.height() > 0) {
                return (long) dim.width() * dim.height();
            }
            return Files.size(path);
        } catch (IOException ex) {
            log.warn("读中间产物失败 path={}", path, ex);
            return 0;
        }
    }

    private List<Path> listProduced(Path tmpDir, String token, Path source) {
        // heif-convert 的命名：第一张是 <prefix>，其余是 <prefix>-1、<prefix>-2…
        // 前缀里带 token，所以不会撞上别的任务（tmp 里并发写着多个）
        String filePrefix = token + ".heif";
        try (Stream<Path> files = Files.list(tmpDir)) {
            return files
                    .filter(Files::isRegularFile)
                    .filter(path -> path.getFileName().toString().startsWith(filePrefix))
                    .filter(path -> path.getFileName().toString().endsWith(".jpg"))
                    .toList();
        } catch (IOException ex) {
            log.warn("列临时目录失败 dir={}", tmpDir, ex);
            return List.of();
        }
    }

    private boolean isHeic(Path source) {
        try (var in = Files.newInputStream(source)) {
            byte[] head = in.readNBytes(HEAD_BYTES);
            // 补到 sniff 要求的最小长度：短文件本来也认不出来
            if (head.length < 12) {
                return false;
            }
            return ImageType.sniff(head).map(d -> "image/heic".equals(d.mime())).orElse(false);
        } catch (IOException ex) {
            return false;
        }
    }

    private boolean probeBinary() {
        try {
            Process process = new ProcessBuilder(binary, "--version")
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
            log.debug("删临时文件失败 path={}", path, ex);
        }
    }
}
