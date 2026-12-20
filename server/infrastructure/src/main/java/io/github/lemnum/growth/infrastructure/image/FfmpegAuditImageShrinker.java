package io.github.lemnum.growth.infrastructure.image;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 用 ffmpeg 把大图压成能送审的 JPEG。
 *
 * <p>按「长边 + 质量」的阶梯逐档尝试：1920/q3 一张手机照片通常几百 KB，远低于 7.5MB 的
 * 原始字节上限；只有极端的噪点图才需要往下降到 1280 / 960。第一档就够时不会多跑进程。
 *
 * <p><b>HEIC 走 {@link HeifPreDecoder}</b>：理由与展示副本一致——ffmpeg 直接读 HEIC 会拿到
 * 缺块的 tile 或躺倒的图，审核看到的就不是用户发的那张。没装 heif-convert 时退回直连 ffmpeg。
 *
 * <p>临时文件放 {@code app.file.tmp}，与副本生成共用一个清理目录（{@code cleanTemp} 按小时
 * 扫残留）；这里无论成功失败都自己删，不指望兜底。
 *
 * <p>ffmpeg 不可用时不抛异常，{@link #shrink} 一律返回空——调用方按"送不了审"走原有降级，
 * 不能让审核客户端因为构建机没装 ffmpeg 就起不来。
 */
@Component
public class FfmpegAuditImageShrinker implements AuditImageShrinker {

    private static final Logger log = LoggerFactory.getLogger(FfmpegAuditImageShrinker.class);

    /**
     * 候选档位：{长边像素, ffmpeg -q:v}。
     *
     * <p>1920 对内容审核足够（涉黄/涉暴/二维码/OCR 都认得出），第一档压完通常几百 KB；
     * 后面两档只给压缩率极低的极端图兜底。
     */
    private static final int[][] LADDER = {
            {1920, 3},
            {1280, 5},
            {960, 6},
    };

    /** stderr 只留最后这么多字符进日志：ffmpeg 的报错动辄一整屏。 */
    private static final int STDERR_TAIL = 400;

    private final Path tmp;
    private final String binary;
    private final long timeoutMillis;
    private final HeifPreDecoder heif;

    /** ffmpeg 在不在。构造时探一次，之后不再探（与副本生成同一口径）。 */
    private final boolean available;

    public FfmpegAuditImageShrinker(@Value("${app.file.tmp:./data/tmp}") String tmp,
                                    @Value("${app.image.ffmpeg:ffmpeg}") String binary,
                                    @Value("${app.image.timeout-ms:8000}") long timeoutMillis,
                                    HeifPreDecoder heif) {
        this.tmp = Paths.get(tmp).toAbsolutePath().normalize();
        this.binary = binary;
        this.timeoutMillis = timeoutMillis;
        this.heif = heif;
        this.available = probe();
        if (!available) {
            log.warn("找不到可用的 ffmpeg（{}），超限图片无法压缩后送审，将按待审处理", binary);
        }
    }

    @Override
    public Optional<byte[]> shrink(byte[] content, String mime, int maxBytes) {
        if (!available || content == null || content.length == 0 || maxBytes <= 0) {
            return Optional.empty();
        }
        String token = System.currentTimeMillis() + "-" + UUID.randomUUID().toString().substring(0, 8);
        Path source = tmp.resolve(token + ".src" + extensionOf(mime));
        Path errFile = tmp.resolve(token + ".err");
        HeifPreDecoder.Result preDecoded = null;
        try {
            Files.createDirectories(tmp);
            Files.write(source, content);
            // HEIC 先解成 JPEG，其余格式（以及没装 heif-convert 的机器）直接拿原文件喂 ffmpeg
            preDecoded = heif.preDecode(source, tmp, token).orElse(null);
            Path input = preDecoded == null ? source : preDecoded.chosen();
            for (int[] step : LADDER) {
                Path out = tmp.resolve(token + ".q" + step[1] + ".jpg");
                try {
                    run(input, out, step[0], step[1], errFile);
                    byte[] shrunk = Files.readAllBytes(out);
                    if (shrunk.length > 0 && shrunk.length <= maxBytes) {
                        log.debug("审核前压缩完成 {} 字节 -> {} 字节（长边 {}） mime={}",
                                content.length, shrunk.length, step[0], mime);
                        return Optional.of(shrunk);
                    }
                } finally {
                    deleteQuietly(out);
                }
            }
            log.warn("审核前压缩三档后仍超过 {} 字节 size={} mime={}", maxBytes, content.length, mime);
            return Optional.empty();
        } catch (IOException ex) {
            log.warn("审核前压缩图片失败 mime={} size={}", mime, content.length, ex);
            return Optional.empty();
        } catch (RuntimeException ex) {
            log.warn("审核前压缩图片失败 mime={} size={}", mime, content.length, ex);
            return Optional.empty();
        } finally {
            deleteQuietly(errFile);
            deleteQuietly(source);
            if (preDecoded != null) {
                preDecoded.all().forEach(FfmpegAuditImageShrinker::deleteQuietly);
            }
        }
    }

    /**
     * 跑一档缩放。参数与 {@link FfmpegVariantDeriver} 保持一致：{@code -map 0:v:0} 只取主图，
     * {@code min(长边, 原宽)} 不放大，{@code -frames:v 1} 防动图产出多帧。
     */
    private void run(Path input, Path out, int edge, int quality, Path errFile) {
        List<String> command = List.of(
                binary, "-hide_banner", "-nostdin", "-loglevel", "error", "-y",
                "-threads", "1",
                "-i", input.toString(),
                "-map", "0:v:0",
                "-vf", "scale=min(" + edge + "\\,iw):-2",
                "-frames:v", "1",
                "-q:v", String.valueOf(quality),
                out.toString());
        try {
            ProcessBuilder pb = new ProcessBuilder(command);
            pb.redirectOutput(ProcessBuilder.Redirect.DISCARD);
            pb.redirectError(errFile.toFile());

            Process process = pb.start();
            if (!process.waitFor(timeoutMillis, TimeUnit.MILLISECONDS)) {
                process.destroyForcibly();
                process.waitFor(2, TimeUnit.SECONDS);
                throw new IllegalStateException("ffmpeg 超时（" + timeoutMillis + "ms）");
            }
            if (process.exitValue() != 0) {
                throw new IllegalStateException("ffmpeg 失败：exit=" + process.exitValue()
                        + " " + tail(errFile));
            }
            if (!Files.isRegularFile(out) || Files.size(out) == 0) {
                throw new IllegalStateException("ffmpeg 没有产出文件");
            }
        } catch (IOException ex) {
            throw new UncheckedIOException("审核前压缩失败", ex);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("审核前压缩被中断");
        }
    }

    /**
     * 给临时输入文件一个与真实格式一致的后缀。
     *
     * <p>ffmpeg 主要靠内容嗅探，但有的解复用器会看扩展名；写错后缀比不写更容易出怪问题。
     */
    private static String extensionOf(String mime) {
        if (mime == null) {
            return ".img";
        }
        return switch (mime) {
            case "image/jpeg" -> ".jpg";
            case "image/png" -> ".png";
            case "image/webp" -> ".webp";
            case "image/heic" -> ".heic";
            default -> ".img";
        };
    }

    private boolean probe() {
        try {
            Process process = new ProcessBuilder(binary, "-version")
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .redirectError(ProcessBuilder.Redirect.DISCARD)
                    .start();
            return process.waitFor(3, TimeUnit.SECONDS) && process.exitValue() == 0;
        } catch (IOException ex) {
            return false;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private static String tail(Path file) {
        try {
            if (!Files.isReadable(file)) {
                return "";
            }
            String text = Files.readString(file, StandardCharsets.UTF_8);
            return text.length() > STDERR_TAIL ? text.substring(text.length() - STDERR_TAIL) : text;
        } catch (IOException ex) {
            return "";
        }
    }

    private static void deleteQuietly(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException ex) {
            // 临时文件的删除失败只值得一条日志，不该盖掉真正的原因
            log.debug("删临时文件失败 path={}", path, ex);
        }
    }
}
