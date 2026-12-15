package io.github.lemnum.growth.infrastructure.image;

import io.github.lemnum.growth.application.port.ImageProbe;
import org.springframework.stereotype.Component;

/**
 * 从文件头读图片尺寸，不解码像素。
 *
 * <h2>为什么不再用 ImageIO</h2>
 * 原实现是 {@code ImageIO.read}，在 JVM 里毫无问题，但打成 native 镜像后一启动就崩：
 * <pre>
 * NoClassDefFoundError: java/awt/GraphicsEnvironment
 *   at java.awt.Toolkit.loadLibraries(Toolkit.java:1293)
 * </pre>
 * {@code javax.imageio} 会把 {@code java.desktop} / AWT 拖进镜像，而 GraalVM 对 AWT 只有
 * 部分支持，需要一整套额外 metadata 才能跑；就算跑起来，为了读两个整数带上整套图形栈也不值。
 *
 * <h2>只需要头，不需要像素</h2>
 * PNG 的宽高在 IHDR 块里（固定偏移），JPEG 在 SOF 段里（扫几个 marker 就到）。
 * 两者都在前几百字节内，读 10MB 的图和解码整张图是完全不必要的开销。
 *
 * <h2>覆盖范围与原来一致</h2>
 * 只认 PNG / JPEG。WebP、HEIC 原本就是"读不出"（ImageIO 没有内置 reader），这里同样返回
 * {@link Dim#UNKNOWN}——这些格式的尺寸只有瀑布流排版用得上，未知就按未知处理，前端不会因此坏掉。
 */
@Component
public class HeaderImageProbe implements ImageProbe {

    private static final byte[] PNG_SIGNATURE = {
            (byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A
    };

    /** PNG：8 字节签名 + 4 字节长度 + "IHDR" + 宽(4) + 高(4)，所以至少 24 字节。 */
    private static final int PNG_MIN_LENGTH = 24;

    @Override
    public Dim probe(byte[] content) {
        if (content == null || content.length < PNG_MIN_LENGTH) {
            return Dim.UNKNOWN;
        }
        if (startsWith(content, PNG_SIGNATURE)) {
            return probePng(content);
        }
        if (isJpeg(content)) {
            return probeJpeg(content);
        }
        return Dim.UNKNOWN;
    }

    private Dim probePng(byte[] content) {
        // 第一个块必须是 IHDR，否则不是合法 PNG（有些工具会塞自定义块，那也不该按 PNG 读）
        if (content[12] != 'I' || content[13] != 'H' || content[14] != 'D' || content[15] != 'R') {
            return Dim.UNKNOWN;
        }
        int width = readInt(content, 16);
        int height = readInt(content, 20);
        return valid(width, height) ? new Dim(width, height) : Dim.UNKNOWN;
    }

    /**
     * 扫 JPEG 段找 SOF（Start Of Frame）。
     *
     * <p>段结构是 {@code FF marker len_hi len_lo payload}，{@code len} 含它自己那两个字节，
     * 所以下一段从 {@code i + 2 + len} 开始。SOF 里偏移 +5 是高度、+7 是宽度（都是大端 2 字节）。
     */
    private Dim probeJpeg(byte[] content) {
        int i = 2; // 跳过 SOI(FFD8)
        int length = content.length;

        while (i + 9 < length) {
            if ((content[i] & 0xFF) != 0xFF) {
                // 理论上不该出现，出现了说明数据错位，继续硬扫只会读出错的值
                return Dim.UNKNOWN;
            }
            int marker = content[i + 1] & 0xFF;

            // 无长度的独立标记：TEM(01)、RST0-7(D0-D7)、SOI(D8)
            if (marker == 0x01 || marker == 0xD8 || (marker >= 0xD0 && marker <= 0xD7)) {
                i += 2;
                continue;
            }
            // EOI 之后不会有 SOF 了
            if (marker == 0xD9) {
                return Dim.UNKNOWN;
            }

            int segmentLength = ((content[i + 2] & 0xFF) << 8) | (content[i + 3] & 0xFF);
            if (segmentLength < 2) {
                return Dim.UNKNOWN;
            }

            if (isStartOfFrame(marker)) {
                int height = ((content[i + 5] & 0xFF) << 8) | (content[i + 6] & 0xFF);
                int width = ((content[i + 7] & 0xFF) << 8) | (content[i + 8] & 0xFF);
                return valid(width, height) ? new Dim(width, height) : Dim.UNKNOWN;
            }

            i += 2 + segmentLength;
        }
        return Dim.UNKNOWN;
    }

    /**
     * SOF0-SOF15，但要排掉三个同名坑：C4(DHT)、C8(JPG 保留)、CC(DAC)。
     * 把它们当 SOF 会把霍夫曼表长度读成宽高。
     */
    private static boolean isStartOfFrame(int marker) {
        return marker >= 0xC0 && marker <= 0xCF
                && marker != 0xC4
                && marker != 0xC8
                && marker != 0xCC;
    }

    private static boolean isJpeg(byte[] content) {
        return (content[0] & 0xFF) == 0xFF && (content[1] & 0xFF) == 0xD8;
    }

    private static boolean startsWith(byte[] content, byte[] prefix) {
        for (int i = 0; i < prefix.length; i++) {
            if (content[i] != prefix[i]) {
                return false;
            }
        }
        return true;
    }

    private static int readInt(byte[] content, int offset) {
        return ((content[offset] & 0xFF) << 24)
                | ((content[offset + 1] & 0xFF) << 16)
                | ((content[offset + 2] & 0xFF) << 8)
                | (content[offset + 3] & 0xFF);
    }

    private static boolean valid(int width, int height) {
        return width > 0 && height > 0;
    }
}
