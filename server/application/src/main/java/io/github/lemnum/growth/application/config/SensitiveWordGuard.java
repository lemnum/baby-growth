package io.github.lemnum.growth.application.config;

import io.github.lemnum.growth.application.error.BizException;
import io.github.lemnum.growth.application.port.SystemConfigPort;
import java.util.Locale;
import org.springframework.stereotype.Component;

/**
 * 本地敏感词校验。家庭名称与用户昵称共用一份实现、一份词表配置。
 *
 * <p><b>为什么不接外部审核</b>：这两处都是短文本、改动频繁，一次 HTTP 往返换来的
 * "更准"不值那份账单和延迟；词表由配置中心维护，改词不用发版，命中即拒、不进待审态。
 *
 * <p><b>归一规则</b>：去所有空白 + 转小写，挡住"傻 逼""FUCK"这类最常见的绕法；
 * 不做拼音/谐音——那需要词表按变体穷举，误伤率比漏拦率更伤用户。
 */
@Component
public class SensitiveWordGuard {

    public static final String BANNED_WORDS_KEY = "family_name_banned_words";

    private final SystemConfigPort config;

    public SensitiveWordGuard(SystemConfigPort config) {
        this.config = config;
    }

    /**
     * @param code    命中时抛出的业务码（家庭名称 1041、昵称 1043）
     * @param subject 文案里用的字段名，例如"家庭名称""昵称"
     */
    public void check(String value, int code, String subject) {
        String raw = config.value(BANNED_WORDS_KEY);
        if (raw == null || raw.isBlank()) {
            return;
        }
        String compact = value == null ? "" : value.replaceAll("\\s+", "").toLowerCase(Locale.ROOT);
        for (String word : raw.split("[,，]")) {
            String w = word.trim().replaceAll("\\s+", "").toLowerCase(Locale.ROOT);
            if (!w.isEmpty() && compact.contains(w)) {
                throw BizException.badRequest(code, subject + "包含不合适的词，请换一个");
            }
        }
    }
}
