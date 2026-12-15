package io.github.lemnum.growth.application.file;

import java.util.Optional;

/**
 * 图片格式嗅探（读魔数，不看客户端声明）。
 *
 * <p><b>为什么不看 {@code Content-Type} 和文件名</b>：两者都由客户端提供。
 * 把 {@code evil.html} 改名成 {@code a.jpg}、Content-Type 填 {@code image/jpeg}，
 * 服务端就会把它当图片存下来，再用 {@code /files/.../a.jpg} 提供出去——
 * 浏览器按扩展名当图片，但有些容器/代理会按其真实内容处理，这是典型的存储型 XSS 入口。
 *
 * <p>扩展名也由嗅探结果决定，不用客户端的：路径里带什么扩展名，服务端说了算。
 */
public final class ImageType {

    private ImageType() {
    }

    /** 嗅探结果。{@code extension} 不带点，直接用于拼路径。 */
    public record Detected(String mime, String extension) {
    }

    private static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A};

    /**
     * @return 只返回白名单内的四种；认不出来（含 GIF、SVG、任意二进制）返回空
     */
    public static Optional<Detected> sniff(byte[] content) {
        if (content == null || content.length < 12) {
            return Optional.empty();
        }
        if (startsWith(content, PNG)) {
            return Optional.of(new Detected("image/png", "png"));
        }
        // JPEG 只认前三个字节 FF D8 FF：SOI + 任意 marker，够区分，不需要解析整段
        if ((content[0] & 0xFF) == 0xFF && (content[1] & 0xFF) == 0xD8 && (content[2] & 0xFF) == 0xFF) {
            return Optional.of(new Detected("image/jpeg", "jpg"));
        }
        // WebP 是 RIFF 容器：0-3 "RIFF"，4-7 长度，8-11 "WEBP"
        if (ascii(content, 0, "RIFF") && ascii(content, 8, "WEBP")) {
            return Optional.of(new Detected("image/webp", "webp"));
        }
        // HEIC 也是 ISO-BMFF：4-7 "ftyp"，8-11 主品牌。iPhone 默认格式，必须收，
        // 否则 iOS 用户选原图直接失败（小程序 chooseMedia 会转 jpg，但 web/原生端不会）
        if (ascii(content, 4, "ftyp")) {
            String brand = new String(content, 8, 4, java.nio.charset.StandardCharsets.US_ASCII);
            if (brand.equals("heic") || brand.equals("heix") || brand.equals("hevc")
                    || brand.equals("hevx") || brand.equals("mif1") || brand.equals("msf1")) {
                return Optional.of(new Detected("image/heic", "heic"));
            }
        }
        return Optional.empty();
    }

    private static boolean startsWith(byte[] content, byte[] prefix) {
        if (content.length < prefix.length) {
            return false;
        }
        for (int i = 0; i < prefix.length; i++) {
            if (content[i] != prefix[i]) {
                return false;
            }
        }
        return true;
    }

    private static boolean ascii(byte[] content, int offset, String expected) {
        if (content.length < offset + expected.length()) {
            return false;
        }
        for (int i = 0; i < expected.length(); i++) {
            if (content[offset + i] != (byte) expected.charAt(i)) {
                return false;
            }
        }
        return true;
    }
}
