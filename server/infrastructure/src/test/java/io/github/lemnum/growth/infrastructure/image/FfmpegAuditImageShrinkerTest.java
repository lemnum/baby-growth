package io.github.lemnum.growth.infrastructure.image;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 审核前压缩：真跑一次 ffmpeg，验尺寸、体积与临时文件清理。
 *
 * <p><b>本机没有 ffmpeg 就整体跳过</b>（与 {@link FfmpegVariantDeriverTest} 同一口径）：
 * 开发机、CI 都可能没装，断言失败信息里不要出现"应该有文件"这种依赖环境的措辞。
 */
class FfmpegAuditImageShrinkerTest {

    /** 与副本生成测试一致：沙盒/IDE 启动的进程经常拿不到完整 PATH。 */
    private static final String WINDOWS_DEV_FFMPEG = "D:\\Program Files\\ffmpeg\\bin\\ffmpeg.exe";

    @TempDir
    Path work;

    private Path tmp;
    private String binary;

    @BeforeEach
    void setUp() {
        tmp = work.resolve("tmp");
        binary = locateFfmpeg();
    }

    @Test
    @DisplayName("大图被缩成上限以内的 JPEG，长边不超过 1920，临时区不留文件")
    void shrinksLargeImageUnderLimit() throws IOException {
        assumeTrue(binary != null, "本机没有 ffmpeg，跳过");
        byte[] source = jpeg(3000, 2000);

        Optional<byte[]> shrunk = shrinker().shrink(source, "image/jpeg", 200_000);

        assertThat(shrunk).isPresent();
        assertThat(shrunk.get().length).isLessThanOrEqualTo(200_000);
        BufferedImage image = ImageIO.read(new ByteArrayInputStream(shrunk.get()));
        assertThat(image).isNotNull();
        assertThat(Math.max(image.getWidth(), image.getHeight())).isLessThanOrEqualTo(1920);
        assertThat(list(tmp)).isEmpty();
    }

    @Test
    @DisplayName("上限压不到就返回空，不抛异常，也不留临时文件")
    void returnsEmptyWhenTargetUnreachable() throws IOException {
        assumeTrue(binary != null, "本机没有 ffmpeg，跳过");

        assertThat(shrinker().shrink(jpeg(1200, 900), "image/jpeg", 10)).isEmpty();
        assertThat(list(tmp)).isEmpty();
    }

    @Test
    @DisplayName("ffmpeg 不可用 → 返回空，不影响审核客户端构造与启动")
    void returnsEmptyWhenFfmpegMissing() throws IOException {
        FfmpegAuditImageShrinker missing = new FfmpegAuditImageShrinker(
                tmp.toString(), "no-such-ffmpeg", 8000, noHeif());

        assertThat(missing.shrink(jpeg(1200, 900), "image/jpeg", 100_000)).isEmpty();
    }

    // ------------------------------------------------------------------ 辅助

    private FfmpegAuditImageShrinker shrinker() {
        return new FfmpegAuditImageShrinker(tmp.toString(), binary, 8000, noHeif());
    }

    /** 禁用的 HEIC 预解码器：这里验的是 ffmpeg 那一段，HEIC 分支在 HeifPreDecoderTest 单独验。 */
    private HeifPreDecoder noHeif() {
        return new HeifPreDecoder("no-such-heif-convert", 8000, new HeaderImageProbe());
    }

    private static byte[] jpeg(int width, int height) throws IOException {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(image, "jpg", out);
        return out.toByteArray();
    }

    private static List<Path> list(Path dir) throws IOException {
        if (!Files.isDirectory(dir)) {
            return List.of();
        }
        try (Stream<Path> files = Files.list(dir)) {
            return files.toList();
        }
    }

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
