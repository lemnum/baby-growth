package com.babygrowth.infrastructure.image;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.babygrowth.application.port.ImageVariantPort.Derived;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.List;
import java.util.stream.Stream;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 真的调一次 ffmpeg，验像素和磁盘，而不是验"调用顺序"。
 *
 * <p>{@code ImageVariantE2ETest} 用假实现替掉这个端口，验的是写库/搬文件的时序；这里补的是
 * 另一半——缩放到底对不对、失败会不会留垃圾。两半合起来才叫覆盖。
 *
 * <p><b>本机没有 ffmpeg 就整体跳过</b>（下次构建可能又在没装 ffmpeg 的机器上），
 * 所以断言失败信息里不要出现"应该有文件"这种依赖环境的措辞。ffmpeg 的绝对路径、
 * 版本与 HEIC 的支持情况记在 {@code docs/dev/ffmpeg.md}。
 */
class FfmpegVariantDeriverTest {

    /**
     * 这台 Windows 开发机上的 ffmpeg。沙盒/IDE 启动的进程经常拿不到完整 PATH，
     * 所以不指望 {@code where ffmpeg} 一定生效，最后兜一手绝对路径。
     */
    private static final String WINDOWS_DEV_FFMPEG = "D:\\Program Files\\ffmpeg\\bin\\ffmpeg.exe";

    @TempDir
    Path work;

    private Path root;
    private Path tmp;
    private String binary;

    @BeforeEach
    void setUp() {
        root = work.resolve("files");
        tmp = work.resolve("tmp");
        binary = locateFfmpeg();
    }

    // ------------------------------------------------------------------ 缩放

    @Test
    @DisplayName("横图：预览 1280、缩略 400，比例不变")
    void scalesLandscapeToLongEdge() throws IOException {
        assumeTrue(binary != null, "本机没有 ffmpeg，跳过");

        String relative = writeSource("big.jpg", 2400, 1800);
        Derived derived = deriver().derive(relative);

        assertThat(size(derived.previewTemp())).isEqualTo(new int[]{1280, 960});
        assertThat(size(derived.thumbTemp())).isEqualTo(new int[]{400, 300});
        // 最终路径带 yyyy/MM，且两档后缀不同——读侧靠后缀区分，撞名会让两档互相覆盖
        assertThat(derived.previewPath()).endsWith(".preview.jpg").contains("/");
        assertThat(derived.thumbPath()).endsWith(".thumb.jpg").contains("/");
    }

    @Test
    @DisplayName("竖图：按宽度算，不会把 900 宽的老照片放大")
    void neverUpscales() throws IOException {
        assumeTrue(binary != null, "本机没有 ffmpeg，跳过");

        // 宽 900 < 1280，预览应保持原宽；高 1600 不参与判断（scale 只看 w）
        String tall = writeSource("tall.jpg", 900, 1600);
        Derived derived = deriver().derive(tall);
        assertThat(size(derived.previewTemp())).isEqualTo(new int[]{900, 1600});

        // 比缩略图还小的图：两个文件都是原尺寸，不做放大
        String small = writeSource("small.jpg", 200, 100);
        Derived tiny = deriver().derive(small);
        assertThat(size(tiny.thumbTemp())).isEqualTo(new int[]{200, 100});
        assertThat(size(tiny.previewTemp())).isEqualTo(new int[]{200, 100});
    }

    // ------------------------------------------------------------------ 多流输入

    @Test
    @DisplayName("多流输入只取第一条流（HEIC 那种 主图+缩略+alpha）")
    void multiStreamInputTakesPrimaryStreamOnly() throws IOException, InterruptedException {
        assumeTrue(binary != null, "本机没有 ffmpeg，跳过");

        // HEIC 是容器：主图、内嵌缩略图、alpha 各占一条流，`-map 0:v` 会把它们全映进同一个
        // jpg，image2 报 "Cannot write more than one file with the same name" 并退出非 0。
        // CI 上放不了真的 HEIC（也没有 ffmpeg），就用两条流的 mp4 造出同样的形状。
        String relative = writeMultiStreamInput("multi.mp4", 800, 600, 200, 150);

        Derived derived = deriver().derive(relative);

        // 取的是第一条（大的那张），不是内嵌的小图
        assertThat(size(derived.thumbTemp())).isEqualTo(new int[]{400, 300});
        assertThat(size(derived.previewTemp())).isEqualTo(new int[]{800, 600});
    }

    // ------------------------------------------------------------------ 落盘

    @Test
    @DisplayName("adopt 之后文件在正式目录，临时区不留东西")
    void adoptMovesIntoFormalTree() throws IOException {
        assumeTrue(binary != null, "本机没有 ffmpeg，跳过");

        Derived derived = deriver().derive(writeSource("a.jpg", 800, 600));
        Path thumbTemp = Path.of(derived.thumbTemp());
        assertThat(Files.exists(thumbTemp)).isTrue();

        deriver().adopt(derived);

        assertThat(Files.exists(thumbTemp)).isFalse();
        assertThat(Files.size(root.resolve(derived.thumbPath()))).isPositive();
        assertThat(Files.size(root.resolve(derived.previewPath()))).isPositive();
        // err 文件在 finally 里删；临时区这一轮之后应该是空的
        assertThat(list(tmp)).isEmpty();
    }

    @Test
    @DisplayName("坏图：抛错，临时区不留半成品")
    void corruptSourceLeavesNoGarbage() throws IOException {
        assumeTrue(binary != null, "本机没有 ffmpeg，跳过");

        Path broken = root.resolve("2026/12/broken.jpg");
        Files.createDirectories(broken.getParent());
        Files.writeString(broken, "这不是一张 jpg");

        assertThatThrownBy(() -> deriver().derive("2026/12/broken.jpg"))
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining("ffmpeg");
        // 半成品留在临时区会被下一个"未生成"的扫描反复拾取，等于每 5 分钟烧一次 CPU
        assertThat(list(tmp)).isEmpty();
    }

    // ------------------------------------------------------------------ 临时区

    @Test
    @DisplayName("cleanTemp 只删过期的，正在写的不碰")
    void cleanTempOnlyRemovesStale() throws IOException {
        assumeTrue(binary != null, "本机没有 ffmpeg，跳过");

        Files.createDirectories(tmp);
        Path stale = Files.writeString(tmp.resolve("old.jpg"), "x");
        Path fresh = Files.writeString(tmp.resolve("new.jpg"), "x");
        Files.setLastModifiedTime(stale, FileTime.fromMillis(System.currentTimeMillis() - 3_600_000));

        int removed = deriver().cleanTemp(60L * 60 * 1000);

        assertThat(removed).isEqualTo(1);
        assertThat(Files.exists(stale)).isFalse();
        assertThat(Files.exists(fresh)).isTrue();
    }

    // ------------------------------------------------------------------ 没有 ffmpeg

    @Test
    @DisplayName("ffmpeg 不在：构造只告警，derive 立刻抛，不去 fork")
    void missingBinaryFailsFast() throws IOException {
        FfmpegVariantDeriver absent = new FfmpegVariantDeriver(
                root.toString(), tmp.toString(), "no-such-ffmpeg-binary-xyz", 8000, noHeif());
        writeSource("b.jpg", 100, 100);

        long started = System.currentTimeMillis();
        assertThatThrownBy(() -> absent.derive("2026/12/b.jpg"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("不可用");
        // fork 一个不存在的可执行文件是毫秒级；这里只防"探测没做、每张图都真起进程"
        assertThat(System.currentTimeMillis() - started).isLessThan(1000);
    }

    // ------------------------------------------------------------------ 辅助

    private FfmpegVariantDeriver deriver() {
        return new FfmpegVariantDeriver(root.toString(), tmp.toString(), binary, 8000, noHeif());
    }

    /**
     * 禁用的 HEIC 预解码器：这几个用例验的是 ffmpeg 那一段，HEIC 分支在
     * {@link HeifPreDecoderTest} 里单独验（Windows 开发机上没有 heif-convert，
     * 这里给它一个必然不存在的名字，等价于"生产里没装 libheif"）。
     */
    private HeifPreDecoder noHeif() {
        return new HeifPreDecoder("no-such-heif-convert", 8000, new HeaderImageProbe());
    }

    /** 画一张纯色 jpg 当原图，返回存储相对路径。 */
    private String writeSource(String name, int width, int height) throws IOException {
        Path path = root.resolve("2026/12").resolve(name);
        Files.createDirectories(path.getParent());
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        ImageIO.write(image, "jpg", path.toFile());
        return "2026/12/" + name;
    }

    /**
     * 造一个含两条视频流的输入文件，形状与 HEIC（主图 + 内嵌缩略）相同。
     *
     * <p>用 lavfi 当场合成，不往仓库里塞二进制样张；mp4 只是壳，被测的是"选流"这一段。
     */
    private String writeMultiStreamInput(String name, int primaryW, int primaryH,
                                        int innerW, int innerH)
            throws IOException, InterruptedException {
        Path path = root.resolve("2026/12").resolve(name);
        Files.createDirectories(path.getParent());
        Process process = new ProcessBuilder(binary, "-hide_banner", "-loglevel", "error", "-y",
                "-f", "lavfi", "-i", "testsrc=size=" + primaryW + "x" + primaryH,
                "-f", "lavfi", "-i", "testsrc2=size=" + innerW + "x" + innerH,
                "-map", "0:v", "-map", "1:v", "-frames:v", "1", path.toString())
                .redirectErrorStream(true)
                .start();
        process.waitFor();
        assertThat(process.exitValue()).isZero();
        return "2026/12/" + name;
    }

    private static int[] size(String file) throws IOException {        BufferedImage image = ImageIO.read(Path.of(file).toFile());
        return new int[]{image.getWidth(), image.getHeight()};
    }

    private static List<Path> list(Path dir) throws IOException {
        if (!Files.isDirectory(dir)) {
            return List.of();
        }
        try (Stream<Path> files = Files.list(dir)) {
            return files.toList();
        }
    }

    /**
     * 按"最具体到最泛化"的顺序找 ffmpeg：命令行属性 → 环境变量 → 本机绝对路径 → PATH。
     *
     * <p>绝对路径排在 PATH 前面是有原因的：这台机器 PATH 里还有一个 octave 自带的
     * mingw64 ffmpeg（旧版本），谁先命中取决于 PATH 顺序，测试结果会跟着装过的软件变。
     *
     * @return 可执行的 ffmpeg，找不到返回 null（用例整体跳过）
     */
    private static String locateFfmpeg() {
        String property = System.getProperty("app.image.ffmpeg");
        String env = System.getenv("IMAGE_FFMPEG");
        for (String candidate : new String[]{property, env, WINDOWS_DEV_FFMPEG, "ffmpeg"}) {
            if (candidate != null && !candidate.isBlank() && usable(candidate)) {
                return candidate;
            }
        }
        return null;
    }

    private static boolean usable(String binary) {
        if (binary.contains("/") || binary.contains("\\")) {
            return Files.isExecutable(Path.of(binary));
        }
        // 光靠名字的（PATH 里的）交给探测：这里只做"能不能跑起来"的判断
        try {
            Process process = new ProcessBuilder(binary, "-version")
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .redirectError(ProcessBuilder.Redirect.DISCARD)
                    .start();
            return process.waitFor() == 0;
        } catch (IOException ex) {
            return false;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return false;
        }
    }
}
