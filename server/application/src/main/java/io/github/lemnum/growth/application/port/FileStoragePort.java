package io.github.lemnum.growth.application.port;

/**
 * 二进制文件的落地端口。
 *
 * <p>为什么把"存字节"单独抽一个端口：V1 只落本地盘，将来换 OSS/COS 时改的应该只是这一层。
 * 应用层拿到的永远是一个**相对路径**（{@code 2026/12/uuid.jpg}），不参与拼 URL ——
 * 路径是存储实现的事，URL 是接口的事，混在一起换存储就得改库。
 */
public interface FileStoragePort {

    /**
     * 写入一份内容。
     *
     * @param content 完整字节（已在用例层做过大小校验，这里不再重复）
     * @param extension 由服务端嗅探出的扩展名，<b>不能用客户端文件名</b>
     * @return 存储相对路径，形如 {@code 2026/12/9f2c...e1.jpg}
     */
    String store(byte[] content, String extension);

    /**
     * 读回一份内容。
     *
     * <p>唯一用途是**发布时送审**：审核端口要的是原始字节，而图片在上传阶段就落盘了，
     * 两者之间隔着一次用户操作（选图 → 写正文 → 发布），不可能把字节一直留在内存里。
     *
     * <p>读不到时抛 {@link java.io.UncheckedIOException}（文件被清理任务删了），
     * 调用方按"这张图审不了"处理，不要让整条日记的审核因此中断。
     */
    byte[] read(String relativePath);

    /**
     * 删除一份内容（审核拒绝、补偿清理、孤儿回收用）。文件不存在视为成功。
     *
     * <p>返回"这次是否真的删掉了一个文件"，而不是 void：清理任务要靠它区分
     * "删掉了"和"早就没了"，否则日志里每轮都会报一批根本没删任何东西的"处理量"。
     * 需要幂等语义的调用方忽略返回值即可——不存在不抛异常，这一点没变。
     */
    boolean delete(String relativePath);
}
