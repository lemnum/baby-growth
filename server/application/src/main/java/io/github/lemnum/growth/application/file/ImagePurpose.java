package io.github.lemnum.growth.application.file;

import io.github.lemnum.growth.application.error.BizException;
import java.util.Locale;

/**
 * 上传这张图要做什么用——决定审核时机。
 *
 * <p><b>为什么由调用方声明而不是服务端猜</b>：同一张图既可能发日记，也可能设成头像。
 * 前者可以"先落库、发布时再异步审"（期间只有作者看得见），后者必须"审过才落盘"
 * （存进去全家立刻可见）。服务端没有后续动作的情报，猜错就是审核形同虚设。
 *
 * <p>不按 avatar/background/cover 细分：三者的审核与校验完全一致，细分只会让前端多记一套枚举。
 */
public enum ImagePurpose {

    /** 发日记用：上传时不审，发布时由 {@code AuditDispatcher} 逐张异步审。 */
    DIARY,
    /** 宝宝头像/背景、家庭封面：上传时同步审，非 PASS 不落盘、不返回 fileId。 */
    PROFILE;

    /** 契约里用小写字符串；非法值报 1000，不静默当成日记图。 */
    public static ImagePurpose parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return DIARY;
        }
        try {
            return valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw BizException.badRequest(1000, "未知的用途参数，只支持 diary / profile");
        }
    }
}
