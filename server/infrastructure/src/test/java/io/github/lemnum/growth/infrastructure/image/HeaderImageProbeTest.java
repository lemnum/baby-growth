package io.github.lemnum.growth.infrastructure.image;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.lemnum.growth.application.port.ImageProbe.Dim;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 文件头解析的正确性。
 *
 * <p>测试用 {@code ImageIO} 生成真实的 PNG / JPEG 字节作为输入——被测实现不依赖 ImageIO，
 * 但输入必须是真图，手搓的假字节证明不了"能读真图"。
 *
 * <p>重点在两处容易读错的地方：
 * <ul>
 *   <li>JPEG 的 SOF 段里，偏移 +5 是高度、+7 是宽度（先高后宽，与直觉相反）</li>
 *   <li>JPEG 段长度包含长度字段自身，少加 2 字节会一路错位</li>
 * </ul>
 */
class HeaderImageProbeTest {

    private final HeaderImageProbe probe = new HeaderImageProbe();

    @Test
    @DisplayName("PNG：读出真实宽高")
    void pngDimensions() throws Exception {
        byte[] png = image(7, 5, "png");

        Dim dim = probe.probe(png);

        assertThat(dim).isEqualTo(new Dim(7, 5));
    }

    @Test
    @DisplayName("JPEG：读出真实宽高（SOF 里先高后宽，读反了这条会挂）")
    void jpegDimensions() throws Exception {
        byte[] jpeg = image(11, 3, "jpg");

        Dim dim = probe.probe(jpeg);

        assertThat(dim).isEqualTo(new Dim(11, 3));
    }

    @Test
    @DisplayName("大尺寸不乱码：宽度超过 255 时两个字节都要算上")
    void wideImage() throws Exception {
        byte[] png = image(1000, 300, "png");

        assertThat(probe.probe(png)).isEqualTo(new Dim(1000, 300));
    }

    @Test
    @DisplayName("截断的 PNG → UNKNOWN，不能抛异常")
    void truncatedPng() throws Exception {
        byte[] png = image(9, 9, "png");
        byte[] truncated = new byte[20];
        System.arraycopy(png, 0, truncated, 0, 20);

        assertThat(probe.probe(truncated)).isEqualTo(Dim.UNKNOWN);
    }

    @Test
    @DisplayName("截断的 JPEG（只有 SOI）→ UNKNOWN")
    void truncatedJpeg() {
        byte[] onlySoi = {(byte) 0xFF, (byte) 0xD8, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00};

        assertThat(probe.probe(onlySoi)).isEqualTo(Dim.UNKNOWN);
    }

    @Test
    @DisplayName("不是图片的字节 → UNKNOWN（改后缀伪装的文件走这条）")
    void notAnImage() {
        byte[] text = "这不是图片，只是一段普通文本内容而已".getBytes();

        assertThat(probe.probe(text)).isEqualTo(Dim.UNKNOWN);
    }

    @Test
    @DisplayName("空内容与 null 都不能抛异常")
    void emptyAndNull() {
        assertThat(probe.probe(new byte[0])).isEqualTo(Dim.UNKNOWN);
        assertThat(probe.probe(null)).isEqualTo(Dim.UNKNOWN);
    }

    @Test
    @DisplayName("PNG 签名对但第一个块不是 IHDR → UNKNOWN（不硬读偏移）")
    void pngWithoutIhdr() throws Exception {
        byte[] png = image(4, 4, "png");
        png[12] = 'X'; // 破坏 IHDR

        assertThat(probe.probe(png)).isEqualTo(Dim.UNKNOWN);
    }

    private static byte[] image(int width, int height, String format) throws Exception {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(image, format, out);
        return out.toByteArray();
    }
}
