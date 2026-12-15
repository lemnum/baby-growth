package io.github.lemnum.growth.application.port;

/**
 * 展示副本的生成端口：把一张原图转成「预览」「缩略」两档。
 *
 * <p>为什么由服务端生成而不是客户端压好再传：
 * <ul>
 *   <li>审核审的是原图，展示的是副本。副本如果是客户端给的，服务端无法确认它真是原图的
 *       缩小版——「审的和看的是两张图」这个洞只能靠三份都送审来补，贵三倍且仍不严密</li>
 *   <li>一次上传一个请求，9 张图不用变成 27 个往返</li>
 *   <li>iOS 上 {@code wx.compressImage} 只吃 JPG，相册里的 PNG 直接失败；服务端没这个限制</li>
 * </ul>
 *
 * <p>为什么是外部进程而不是 {@code javax.imageio}：后者会把 {@code java.desktop}/AWT
 * 拖进 native 镜像，这正是 {@code HeaderImageProbe} 当初改成读文件头的原因。ffmpeg 是
 * 独立可执行文件，不碰 JVM 的图形栈，{@code nativeCompile} 照样可用。
 */
public interface ImageVariantPort {

    /**
     * 把原图转成两档，写进临时区。
     *
     * <p>返回的 {@code *Path} 是**最终**相对路径（{@code yyyy/MM/uuid.thumb.jpg}），
     * 但此刻文件还在临时区。调用方先把它写进库、再调 {@link #adopt} 搬过去——
     * 这个顺序保证「库里有路径」时文件一定在，反过来则会有一段库指向空文件的窗口。
     *
     * @param sourcePath 原图的存储相对路径
     * @throws RuntimeException 转不出来（ffmpeg 不在、超时、退出码非 0、输入损坏）
     */
    Derived derive(String sourcePath);

    /** 把临时文件搬到最终位置。失败时调用方必须把库里的列清回 NULL。 */
    void adopt(Derived derived);

    /** 丢弃临时文件（写库被 CAS 拒绝、或 adopt 失败）。 */
    void discard(Derived derived);

    /**
     * 清掉临时区里超过指定时长的残留文件。
     *
     * @return 删掉的文件数
     */
    int cleanTemp(long olderThanMillis);

    /**
     * 一次生成的结果。
     *
     * @param thumbTemp   缩略图的临时绝对路径
     * @param thumbPath   缩略图的最终相对路径（写库用）
     * @param previewTemp 预览图的临时绝对路径
     * @param previewPath 预览图的最终相对路径（写库用）
     */
    record Derived(String thumbTemp, String thumbPath, String previewTemp, String previewPath) {
    }
}
