package io.github.lemnum.growth.application.port;

/**
 * 读图片像素尺寸。
 *
 * <p>宽高<b>必须服务端读</b>，不能信前端传的：前端拿到的是"选中时"的尺寸，
 * 可能被压缩/裁剪过；还有人会手改请求体把宽高填成 1×1 骗过瀑布流排版。
 *
 * <p>抽成端口而不是直接在用例层调 {@code ImageIO}：{@code java.desktop} 在无头容器里
 * 常常被裁掉，换实现（比如读 EXIF 的库）时不该动用例层。
 */
public interface ImageProbe {

    /** 像素尺寸。读不出来（WebP/HEIC 等 JDK 不支持的格式）返回 {@code 0 × 0}，不是异常。 */
    record Dim(int width, int height) {

        public static final Dim UNKNOWN = new Dim(0, 0);
    }

    Dim probe(byte[] content);
}
