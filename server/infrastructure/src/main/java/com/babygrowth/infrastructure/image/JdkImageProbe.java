package com.babygrowth.infrastructure.image;

import com.babygrowth.application.port.ImageProbe;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import javax.imageio.ImageIO;
import org.springframework.stereotype.Component;

/**
 * 用 JDK 自带的 {@code ImageIO} 读尺寸，零依赖。
 *
 * <p>只对 JPEG / PNG 有效：WebP、HEIC 没有内置 reader，{@code read} 会返回 null。
 * 这不是缺陷，是取舍——为了读尺寸引一个 native 解码库（libwebp/libheif）会把部署复杂度
 * 从"一个 jar"变成"要装系统库"，而这些格式的尺寸只有瀑布流排版用得上，未知就按未知处理。
 */
@Component
public class JdkImageProbe implements ImageProbe {

    public JdkImageProbe() {
        // 默认实现会把解码流先落临时文件（ImageIO 的磁盘缓存）。
        // 图片最大 10MB 且只读头部，走内存更快，也避免容器里 /tmp 只读时报错
        ImageIO.setUseCache(false);
    }

    @Override
    public Dim probe(byte[] content) {
        try (ByteArrayInputStream in = new ByteArrayInputStream(content)) {
            BufferedImage image = ImageIO.read(in);
            if (image == null) {
                return Dim.UNKNOWN;
            }
            return new Dim(image.getWidth(), image.getHeight());
        } catch (IOException | RuntimeException ex) {
            // 文件损坏、截断、格式伪装都会走到这里：当作读不出来，不要让它变成 500
            return Dim.UNKNOWN;
        }
    }
}
