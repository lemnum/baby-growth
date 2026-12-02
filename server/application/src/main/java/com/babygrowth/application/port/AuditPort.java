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
}
