package com.babygrowth.application.port;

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
     * 删除一份内容（审核拒绝、补偿清理用）。文件不存在视为成功——幂等比"报错让调用方判断"更有用。
     */
    void delete(String relativePath);
}
