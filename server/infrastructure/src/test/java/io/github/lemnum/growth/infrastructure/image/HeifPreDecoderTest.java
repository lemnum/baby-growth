package io.github.lemnum.growth.infrastructure.image;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * HEIC 预解码的三件事：什么时候该介入、多张输出里挑哪张、真跑一次解出行不行。
 *
 * <p>前两类用假文件和小图造，不依赖外部工具；{@link #decodesRealHeic()} 真 fork 一次
 * heif-convert，本机没有工具就跳过（CI 上常态）。工具的位置与安装方式见
 * {@code docs/dev/ffmpeg.md}。
 */
class HeifPreDecoderTest {

    /**
     * 这台 Windows 开发机上的 heif-convert：MSYS2 的 libheif 包解开放在这里，
     * 依赖的 DLL 都在同一个 bin 目录，见 {@code docs/dev/ffmpeg.md}。
     */
    private static final String WINDOWS_DEV_HEIF =
            "D:\\Program Files\\libheif\\mingw64\\bin\\heif-convert.exe";

    @TempDir
    Path work;

    @Test
    @DisplayName("多张输出里挑面积最大的（拼好的网格，而不是 tile）")
    void picksLargestArea() throws IOException {
        // heif-convert 会把 tile、缩略图、拼好的主图都写出来，名字顺序不代表重要性
        Path tile = jpg("x-1.jpg", 512, 512);
        Path thumb = jpg("x-2.jpg", 320, 212);
        Path composite = jpg("x-3.jpg", 4032, 3024);

        Path chosen = decoder().pickLargest(List.of(tile, thumb, composite));

        assertThat(chosen).isEqualTo(composite);
    }

    @Test
    @DisplayName("面积相同按文件名，结果不随目录顺序变")
    void tiesAreDeterministic() throws IOException {
        // 竖拍照片转正后面积和原图一样（W×H 互换），此时不能靠面积分胜负
        Path second = jpg("x-2.jpg", 720, 1280);
        Path first = jpg("x-1.jpg", 1280, 720);

        assertThat(decoder().pickLargest(List.of(second, first)))
                .isEqualTo(decoder().pickLargest(List.of(first, second)));
        assertThat(decoder().pickLargest(List.of(second, first))).isEqualTo(first);
    }

    @Test
    @DisplayName("不是 HEIC 就不介入，直接把原文件留给 ffmpeg")
    void leavesNonHeicAlone() throws IOException {
        Path jpeg = jpg("photo.jpg", 100, 100);

        assertThat(decoder().preDecode(jpeg, work.resolve("tmp"), "t1")).isEmpty();
    }

    @Test
    @DisplayName("没装 heif-convert 时也不介入（开发机常态）")
    void skipsWhenBinaryMissing() throws IOException {
        Path heic = heicHead("photo.heic");

        assertThat(decoder().available()).isFalse();
        assertThat(decoder().preDecode(heic, work.resolve("tmp"), "t2")).isEmpty();
    }

    // ------------------------------------------------------------------ 真跑一次

    @Test
    @DisplayName("真跑 heif-convert：样张解出整张图，尺寸对")
    void decodesRealHeic() throws IOException {
        String heif = locateHeif();
        assumeTrue(heif != null, "本机没有 heif-convert，跳过");

        Path src = work.resolve("rainbow.heic");
        try (InputStream in = getClass().getResourceAsStream("/images/rainbow-451x461.heic")) {
            assertThat(in).as("测试样张丢了").isNotNull();
            Files.copy(in, src);
        }

        HeifPreDecoder.Result result = new HeifPreDecoder(heif, 20000, new HeaderImageProbe())
                .preDecode(src, work.resolve("tmp"), "t3")
                .orElseThrow(() -> new AssertionError("嗅探应当认定它是 HEIC"));

        assertThat(result.all()).isNotEmpty();
        BufferedImage chosen = ImageIO.read(result.chosen().toFile());
        assertThat(chosen.getWidth()).isEqualTo(451);
        // 样张的宽高不是 2 的整数倍，缩放前后差一两像素，别把断言写死
        assertThat(chosen.getHeight()).isBetween(458, 466);
    }

    // ------------------------------------------------------------------ 辅助

    /**
     * 按"最具体到最泛化"找 heif-convert：命令行属性 → 环境变量 → 本机绝对路径 → PATH。
     *
     * <p>探测必须用 {@code --version}：libheif 的 CLI 只认双横线，单横线会被当成输入文件名。
     */
    private static String locateHeif() {
        String property = System.getProperty("app.image.heif");
        String env = System.getenv("IMAGE_HEIF");
        for (String candidate : new String[]{property, env, WINDOWS_DEV_HEIF, "heif-convert"}) {
            if (candidate != null && !candidate.isBlank() && usable(candidate)) {
                return candidate;
            }
        }
        return null;
    }

    private static boolean usable(String binary) {
        try {
            Process process = new ProcessBuilder(binary, "--version")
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

    /** 一律指向不存在的可执行文件：选择规则不依赖外部工具，别的规则单独验。 */
    private HeifPreDecoder decoder() {
        return new HeifPreDecoder("no-such-heif-convert", 8000, new HeaderImageProbe());
    }

    private Path jpg(String name, int width, int height) throws IOException {
        Path path = work.resolve(name);
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        ImageIO.write(image, "jpg", path.toFile());
        return path;
    }

    /** 只造个 HEIC 文件头（够嗅探用），内容不必是真图——这条用例验的是"要不要介入"。 */
    private Path heicHead(String name) throws IOException {
        byte[] head = new byte[32];
        head[4] = 'f';
        head[5] = 't';
        head[6] = 'y';
        head[7] = 'p';
        head[8] = 'h';
        head[9] = 'e';
        head[10] = 'i';
        head[11] = 'c';
        Path path = work.resolve(name);
        Files.write(path, head);
        return path;
    }
}
