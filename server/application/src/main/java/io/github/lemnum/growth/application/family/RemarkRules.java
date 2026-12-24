package io.github.lemnum.growth.application.family;

import io.github.lemnum.growth.application.error.BizException;

/**
 * 备注的统一口径：成员备注（V19）与邀请时预填的备注（V28）必须是同一套规则。
 *
 * <p>规则只有两条：
 * <ul>
 *   <li>空白归一成 {@code null}——"没备注"只有一种表示，前端判 null 就够；</li>
 *   <li>最长 {@value #MAX_LENGTH} 个字，超了直接 400/1020，<b>不静默截断</b>——
 *       截到一半的备注（"外婆家的二"）用户看不懂是被改了还是没保存。</li>
 * </ul>
 * 写在两处必然漂移（邀请时能填 30 字、进成员后却改不回去），所以收敛到这一份。
 */
final class RemarkRules {

    /** 备注长度上限。成员卡片一行放得下，不会再截断显示，所以超了直接拒。 */
    static final int MAX_LENGTH = 20;

    private RemarkRules() {
    }

    /** 归一化 + 校验长度。返回 {@code null} 表示清除 / 没填。 */
    static String normalizeAndValidate(String remark) {
        String normalized = normalize(remark);
        if (normalized != null && normalized.length() > MAX_LENGTH) {
            throw BizException.badRequest(1020, "备注最多 " + MAX_LENGTH + " 个字");
        }
        return normalized;
    }

    /** 只归一化（不校验）：给已经过校验的入口复用，或需要单独判断空白的场景。 */
    static String normalize(String remark) {
        if (remark == null) {
            return null;
        }
        String trimmed = remark.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
