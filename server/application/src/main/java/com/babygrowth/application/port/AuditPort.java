package com.babygrowth.application.port;

/**
 * 内容审核出站端口。
 *
 * <p>三态而不是布尔：审核有"还没结果"这一态，把它压成失败会让用户已经上传的图片白费
 * （07 §3.3）。调用方必须显式处理 {@link Verdict#PENDING}，不能靠 try/catch 兜。
 *
 * <p><b>不能放在事务里调用</b>：真实实现是一次 HTTP 往返，SQLite 是单写者，
 * 把网络 IO 塞进事务会把整库写锁住（07 §0.3）。
 */
public interface AuditPort {

    /** 审核裁决。 */
    enum Verdict {
        /** 通过：家人可见。 */
        PASS,
        /** 驳回：仅作者可见，可编辑后重新提交。 */
        REJECT,
        /** 未出结果（超时/异步）：仅作者可见，带"审核中"角标。 */
        PENDING
    }

    /**
     * 审核结果。
     *
     * @param reason 驳回原因，直接展示给用户；通过/待定时为 null
     */
    record Result(Verdict verdict, String reason) {

        public static Result pass() {
            return new Result(Verdict.PASS, null);
        }

        public static Result reject(String reason) {
            return new Result(Verdict.REJECT, reason);
        }

        public static Result pending() {
            return new Result(Verdict.PENDING, null);
        }

        public boolean passed() {
            return verdict == Verdict.PASS;
        }
    }

    /**
     * 审核一条日记的文本内容。
     *
     * @param title 可空
     * @param text  可空
     */
    Result judge(String title, String text);

    /**
     * 审核一张图片（上传时同步做，07 §3.1 第 5 步）。
     *
     * <p><b>为什么在入库前审</b>：{@code file_asset} 没有审核状态列，落库后再驳回就得删行，
     * 而删行会让"已被引用"的判断变复杂。先判后存，库里只会留下已经通过的图。
     *
     * <p><b>为什么给字节而不是宽高</b>：真实审核要把图送出去看（涉黄/涉暴/二维码/OCR），
     * 宽高和体积判不出任何东西。曾经按 {@code (mime, size, width, height)} 设计过，
     * 接真实现时才发现签名里根本没有可审的内容——这类"看着够用、一接就废"的入参
     * 是端口设计最容易犯的错。宽高已经被 {@code ImageProbe} 记进 {@code file_asset} 了，
     * 端口不需要再拿一份。
     *
     * <p>裁决为 {@link Verdict#PENDING} 时按"暂未发现问题"处理并告警——上传接口没有
     * "待审"这个返回态，把文件扣着不给 {@code fileId} 只会让用户白等一场。
     *
     * @param content 原始字节（未编码）
     * @param mime    已嗅探出的真实类型，不是客户端声明的
     */
    Result judgeImage(byte[] content, String mime);
}
