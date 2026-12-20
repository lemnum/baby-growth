package io.github.lemnum.growth.infrastructure.image;

import java.util.Optional;

/**
 * 审核前压缩：把超过送审上限的大图缩成能送上审核接口的小图。
 *
 * <p><b>为什么要有这一层</b>：腾讯 IMS 只收 Base64 后小于 10MB 的图片（原图约 7.5MB）。
 * 原图上限提到 20MB 后，直出的大照片一进 {@code judgeImage} 就超限，原来只能按 {@code PENDING}
 * 放行并在日志里记 ERROR——传大图等于没审。压缩后送审，审的仍是同一张图的内容，
 * 只是尺寸小到能装进接口。
 *
 * <p>本接口在 infrastructure 层，只给腾讯云客户端这类受接口体积限制的实现用；
 * application 层的 {@code AuditPort} 语义不变（传原图字节）。
 */
public interface AuditImageShrinker {

    /**
     * 把图片压成 JPEG，且字节数不超过 {@code maxBytes}。
     *
     * <p>只会缩小，不会放大。返回的字节由调用方按 JPEG 处理（审核接口不校验 mime，
     * 但日志里要如实写）。
     *
     * @param content  原图字节（未编码）
     * @param mime     已嗅探出的真实类型
     * @param maxBytes 压缩后允许的最大原始字节数
     * @return 压缩后的 JPEG 字节；缩不下来（工具不在、超时、图片损坏、压到最低档仍超）返回空
     */
    Optional<byte[]> shrink(byte[] content, String mime, int maxBytes);
}
