package com.babygrowth.infrastructure.image;

import static org.assertj.core.api.Assertions.assertThat;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * HEIC 预解码的两条规则：什么时候该介入、多张输出里挑哪张。
 *
 * <p>真跑 heif-convert 的部分无法在这里验（Windows 开发机没有 libheif），
 * 那一段靠"服务端镜像里手动跑一遍"兜着，记录在 {@code docs/dev/ffmpeg.md}。
 */
class HeifPreDecoderTest {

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

    // ------------------------------------------------------------------ 辅助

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
