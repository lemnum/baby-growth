package io.github.lemnum.growth.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 守卫测试：E2E 测试的手机号样例不能跨测试类重复。
 *
 * <p>为什么需要它：E2E 用例共用一个 SQLite 库，短信频控又是按手机号累计的
 * （60 秒内重发 → 6001，24 小时超 5 次 → 6002）。两个测试类撞号时，先跑的类建了号，
 * 后跑的类在 {@code login()} 里发码就会 429，表现为"偶发失败"，单独跑某个类却永远复现不了。
 * 这类问题靠注释里的分配表防不住（已经撞过 5 组），改成每次跑测试都静态扫一遍。
 *
 * <p>同时识别两种写法：直接写在用例里的 11 位号码字面量，以及 {@code PHONE_BASE + "001"}。
 */
class TestPhoneAllocationTest {

    /** 前后不能再接数字，避免把被测试代码里的订单号 / 时间戳误当手机号。 */
    private static final Pattern PHONE = Pattern.compile("(?<!\\d)(1[3-9]\\d{9})(?!\\d)");
    private static final Pattern PHONE_BASE = Pattern.compile("PHONE_BASE\\s*=\\s*\"(\\d{6,11})\"");
    private static final Pattern PHONE_BASE_CONCAT = Pattern.compile("PHONE_BASE\\s*\\+\\s*\"(\\d+)\"");

    @Test
    @DisplayName("E2E 测试的手机号不能跨测试类重复")
    void phoneNumbersAreUniqueAcrossE2eTestClasses() throws IOException {
        Path root = Path.of(System.getProperty("user.dir"), "src", "test", "java");
        assertThat(Files.isDirectory(root)).as("测试源码目录应存在: %s", root).isTrue();

        Map<String, Set<String>> owners = new TreeMap<>();
        try (Stream<Path> files = Files.walk(root)) {
            for (Path file : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                String source = Files.readString(file, StandardCharsets.UTF_8);
                String className = file.getFileName().toString().replace(".java", "");

                Matcher literal = PHONE.matcher(source);
                while (literal.find()) {
                    owners.computeIfAbsent(literal.group(1), k -> new TreeSet<>()).add(className);
                }

                Matcher base = PHONE_BASE.matcher(source);
                if (base.find()) {
                    String baseValue = base.group(1);
                    Matcher concat = PHONE_BASE_CONCAT.matcher(source);
                    while (concat.find()) {
                        String phone = baseValue + concat.group(1);
                        if (phone.length() == 11 && phone.matches("1[3-9]\\d{9}")) {
                            owners.computeIfAbsent(phone, k -> new TreeSet<>()).add(className);
                        }
                    }
                }
            }
        }

        List<String> collisions = owners.entrySet().stream()
                .filter(e -> e.getValue().size() > 1)
                .map(e -> e.getKey() + " -> " + String.join(", ", e.getValue()))
                .toList();
        assertThat(collisions)
                .as("同一手机号被多个 E2E 测试类使用，会触发短信频控串扰；请按 E2eSupport#login 的分配表换号段")
                .isEmpty();
    }
}
