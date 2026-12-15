package io.github.lemnum.growth.application.port;

/**
 * 内容审核出站端口。
 *
 * <p>三态而不是布尔：审核有"还没结果"这一态，把它压成失败会让用户已经上传的图片白费
 * （07 §3.3）。调用方必须显式处理 {@link Verdict#PENDING}，不能靠 try/catch 兜。
 *
 * <p><b>不能放在事务里调用</b>：真实实现是一次 HTTP 往返，SQLite 是单写者，
 * 把网络 IO 塞进事务会把整库写锁住（07 §0.3）。
 *
 * <p><b>这个端口改过两次签名，两次都是同一个毛病</b>：先按
 * {@code (mime, size, width, height)} 设计图片审核，接腾讯云时发现里面没有可审的内容；
 * 再按 {@code (title, text)} 设计文本审核，接微信时发现缺 {@code openid}。
 * 都是把接口想象得比现实干净——审核从来不是"审一段内容"，
 * 而是"审某个人在某场景下发的某段内容"，缺了"谁"和"在哪"，接真实现就得返工。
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
     * @param openid 作者的微信 openid，<b>可空</b>——微信的 {@code msg_sec_check} 必须带它
     *               （官方要求"用户需在近两小时访问过小程序"），腾讯云与假实现用不到。
     *               取不到时微信实现只能降级为待审，不能当成通过，原因见下。
     * @param title  可空
     * @param text   可空
     */
    Result judge(String openid, String title, String text);

    /**
     * 审核一张图片。调用点两处、时序不同：发日记走异步审（落库后仅作者可见，可停 PENDING）；
     * 档案图上传走同步审（写盘前必须 PASS，PENDING 也拒绝）。用途由调用方决定，端口不猜。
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
     * <p>{@link Verdict#PENDING} 由调用方决定怎么处理：日记落库后停在 auditing 等后台回填；
     * 档案图这条路径必须当成失败——没有"仅作者可见"的中间态，不能把"没结论"当通过。
     *
     * @param content 原始字节（未编码）
     * @param mime    已嗅探出的真实类型，不是客户端声明的
     * @param openid  作者的微信 openid，可空，理由同 {@link #judge}
     */
    Result judgeImage(byte[] content, String mime, String openid);
}
