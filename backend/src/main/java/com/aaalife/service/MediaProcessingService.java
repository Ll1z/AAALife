package com.aaalife.service;

import com.aaalife.common.FileNameUtils;
import com.aaalife.config.AppProperties;
import com.aaalife.domain.Media;
import com.aaalife.domain.MediaKind;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * 第 4 期媒体处理核心（不碰数据库/不移动 storage_key 文件，便于 worker 做状态与并发控制）：
 * - 图片：ImageMagick convert（保留格式/auto-orient/长边 1920 只缩不放/去 EXIF/按格式质量），
 *   identify 校验输出宽高；原图本就在上限内且压缩产物更大时保留原文件（只存一份）。
 * - 视频：ffprobe 取宽高/fps/时长/音轨 → ffmpeg（H.264 High/yuv420p/CRF25/medium；>30fps 才降 30；
 *   横屏/方形 1920x1080、竖屏 1080x1920、只缩不放；有音轨才 AAC 128k/48k/2ch；faststart；去元数据）
 *   → ffprobe 校验并读取最终宽高/时长。
 * - 输出临时文件统一为 ${MEDIA_PROCESS_TMP_DIR}/banmu-media-*；成功时返回给 worker 替换，失败时清理并抛出
 *   {@link MediaProcessException}（userMessage 安全简短，stderr 只进日志）。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MediaProcessingService {

    private static final String MEDIA_TMP_PREFIX = "banmu-media-";
    private static final String CMD_TMP_PREFIX = "banmu-cmd-";

    private final AppProperties appProperties;
    private final ExternalCommandRunner commandRunner;

    /**
     * 处理结果：outputFile=null 表示保留原文件（原图在上限内且压缩产物更大）；否则 outputFile 为临时输出，
     * 由 worker 移动覆盖 storage_key 对应文件（同一份存储，不保留原件）。
     */
    public record Outcome(Path outputFile, boolean replacedFile, long newFileSize, String mimeType,
                          String originalName, Integer width, Integer height, Long durationMs) {
    }

    public Outcome process(Media media, Path sourcePath) {
        if (media.getMediaType() == MediaKind.IMAGE) {
            return processImage(media, sourcePath);
        }
        return processVideo(media, sourcePath);
    }

    // ------------------------------------------------------------------ 图片

    private Outcome processImage(Media media, Path sourcePath) {
        AppProperties.Media cfg = appProperties.media();
        Path source = sourcePath.toAbsolutePath().normalize();
        String ext = imageExtension(media);
        if (ext == null) {
            throw new MediaProcessException("图片处理失败，请稍后重试", "format", "unsupported image extension");
        }
        long originalSize = fileSize(source);
        Path temp = newTempFile("img-" + media.getId(), "." + ext);
        try {
            List<String> convertCmd = MediaCommandBuilder.imageConvertCommand(cfg.convert(), source, temp, ext,
                    cfg.imageMaxEdge(), cfg.imageJpegQuality(), cfg.imageWebpQuality());
            ExternalCommandRunner.Result convert = commandRunner.run(convertCmd, cfg.imageTimeoutSeconds(), "convert");
            if (convert.timedOut()) {
                throw new MediaProcessException("图片处理超时，请稍后重试", "convert", "convert timed out",
                        convert.stderrTail());
            }
            if (convert.exitCode() != 0) {
                throw new MediaProcessException("图片压缩失败，请稍后重试", "convert",
                        "convert exit=" + convert.exitCode(), convert.stderrTail());
            }
            long outputSize = requireNonEmpty(temp, "convert", "图片压缩失败，请稍后重试", convert.stderrTail());

            int[] outDims = identify(cfg.identify(), temp, cfg.imageTimeoutSeconds(), "identify-output");
            int width = outDims[0];
            int height = outDims[1];
            if (Math.max(width, height) > cfg.imageMaxEdge()) {
                throw new MediaProcessException("图片处理结果校验失败，请稍后重试", "validate",
                        "output " + width + "x" + height + " exceeds max edge " + cfg.imageMaxEdge());
            }

            // 仅当原图本身就在长边上限内、且压缩产物更大时，保留原文件（仍只存一份）
            int[] sourceDims = tryIdentify(cfg.identify(), source, cfg.imageTimeoutSeconds());
            boolean originalWithinLimit = sourceDims != null
                    && Math.max(sourceDims[0], sourceDims[1]) <= cfg.imageMaxEdge();
            if (originalWithinLimit && outputSize > originalSize) {
                deleteQuietly(temp);
                log.info("图片压缩产物更大，保留原文件 mediaId={} originalSize={} outputSize={} dims={}x{}",
                        media.getId(), originalSize, outputSize, width, height);
                return new Outcome(null, false, originalSize, media.getMimeType(), media.getOriginalName(),
                        width, height, null);
            }
            return new Outcome(temp, true, outputSize, media.getMimeType(), media.getOriginalName(),
                    width, height, null);
        } catch (RuntimeException ex) {
            deleteQuietly(temp);
            throw ex;
        }
    }

    // ------------------------------------------------------------------ 视频

    private Outcome processVideo(Media media, Path sourcePath) {
        AppProperties.Media cfg = appProperties.media();
        Path source = sourcePath.toAbsolutePath().normalize();
        long originalSize = fileSize(source);
        long probeTimeout = Math.max(10, Math.min(cfg.videoTimeoutSeconds(), 120));

        ExternalCommandRunner.Result probeResult = commandRunner.run(
                MediaCommandBuilder.videoProbeCommand(cfg.ffprobe(), source), probeTimeout, "ffprobe");
        if (probeResult.timedOut() || probeResult.exitCode() != 0) {
            throw new MediaProcessException("视频信息读取失败，请稍后重试", "probe",
                    "ffprobe timedOut=" + probeResult.timedOut() + " exit=" + probeResult.exitCode(),
                    probeResult.stderrTail());
        }
        VideoProbe probe;
        try {
            probe = MediaProbeParser.parseVideoProbe(probeResult.stdout());
        } catch (IllegalArgumentException ex) {
            throw new MediaProcessException("视频信息读取失败，请稍后重试", "probe", ex.getMessage(),
                    probeResult.stderrTail());
        }

        Path temp = newTempFile("video-" + media.getId(), ".mp4");
        try {
            List<String> cmd = MediaCommandBuilder.videoTranscodeCommand(cfg.ffmpeg(), source, temp, probe,
                    cfg.videoMaxLongEdge(), cfg.videoMaxShortEdge(), cfg.videoMaxFps(), cfg.videoCrf(),
                    cfg.videoPreset(), cfg.videoAudioBitrate());
            ExternalCommandRunner.Result transcode = commandRunner.run(cmd, cfg.videoTimeoutSeconds(), "ffmpeg");
            if (transcode.timedOut()) {
                throw new MediaProcessException("视频处理超时，请稍后重试", "ffmpeg", "ffmpeg timed out",
                        transcode.stderrTail());
            }
            if (transcode.exitCode() != 0) {
                throw new MediaProcessException("视频转码失败，请稍后重试", "ffmpeg",
                        "ffmpeg exit=" + transcode.exitCode(), transcode.stderrTail());
            }
            long outputSize = requireNonEmpty(temp, "ffmpeg", "视频转码失败，请稍后重试", transcode.stderrTail());

            ExternalCommandRunner.Result outProbeResult = commandRunner.run(
                    MediaCommandBuilder.videoProbeCommand(cfg.ffprobe(), temp), probeTimeout, "ffprobe-output");
            if (outProbeResult.timedOut() || outProbeResult.exitCode() != 0) {
                throw new MediaProcessException("视频处理结果校验失败，请稍后重试", "validate",
                        "output ffprobe timedOut=" + outProbeResult.timedOut()
                                + " exit=" + outProbeResult.exitCode(), outProbeResult.stderrTail());
            }
            VideoProbe output;
            try {
                output = MediaProbeParser.parseVideoProbe(outProbeResult.stdout());
            } catch (IllegalArgumentException ex) {
                throw new MediaProcessException("视频处理结果校验失败，请稍后重试", "validate",
                        ex.getMessage(), outProbeResult.stderrTail());
            }
            if (!withinVideoLimits(output.width(), output.height(), cfg.videoMaxLongEdge(), cfg.videoMaxShortEdge())) {
                throw new MediaProcessException("视频处理结果校验失败，请稍后重试", "validate",
                        "output " + output.width() + "x" + output.height() + " exceeds limits");
            }
            Long durationMs = output.durationMs() != null ? output.durationMs() : probe.durationMs();
            String mp4Name = MediaCommandBuilder.originalNameToMp4(media.getOriginalName());
            log.info("视频转码完成 mediaId={} source={}x{}@{}/s audio={} -> output={}x{} durationMs={} "
                            + "size={}->{}", media.getId(), probe.width(), probe.height(),
                    String.format(java.util.Locale.ROOT, "%.2f", probe.fps()), probe.hasAudio(),
                    output.width(), output.height(), durationMs, originalSize, outputSize);
            return new Outcome(temp, true, outputSize, "video/mp4", mp4Name,
                    output.width(), output.height(), durationMs);
        } catch (RuntimeException ex) {
            deleteQuietly(temp);
            throw ex;
        }
    }

    // ------------------------------------------------------------------ 临时目录

    /**
     * 清理处理临时目录中本服务创建的临时文件（banmu-media-* / banmu-cmd-*），启动时调用。
     * 只删文件名带固定前缀的普通文件，不递归删除目录，避免误删共享目录里的其它文件。
     *
     * @return 删除的文件数
     */
    public int cleanupTempDirectory() {
        Path dir = Path.of(appProperties.media().processTmpDir()).toAbsolutePath().normalize();
        if (!Files.isDirectory(dir)) {
            return 0;
        }
        int deleted = 0;
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(dir)) {
            for (Path entry : stream) {
                String name = entry.getFileName().toString();
                if ((name.startsWith(MEDIA_TMP_PREFIX) || name.startsWith(CMD_TMP_PREFIX)) && Files.isRegularFile(entry)) {
                    try {
                        Files.deleteIfExists(entry);
                        deleted++;
                    } catch (IOException ex) {
                        log.warn("清理处理临时文件失败 path={}: {}", entry.getFileName(), ex.toString());
                    }
                }
            }
        } catch (IOException ex) {
            log.warn("清理处理临时目录失败 dir={}: {}", dir, ex.toString());
        }
        return deleted;
    }

    // ------------------------------------------------------------------ helpers

    private String imageExtension(Media media) {
        String ext = FileNameUtils.extensionOf(media.getOriginalName());
        if (ext == null) {
            ext = FileNameUtils.extensionOf(media.getStorageKey());
        }
        if (ext == null) {
            return null;
        }
        return FileValidator.IMAGE_EXTENSIONS.contains(ext) ? ext : null;
    }

    private Path newTempFile(String tag, String suffix) {
        Path dir = Path.of(appProperties.media().processTmpDir()).toAbsolutePath().normalize();
        try {
            Files.createDirectories(dir);
            return Files.createTempFile(dir, MEDIA_TMP_PREFIX + tag + "-", suffix);
        } catch (IOException ex) {
            throw new MediaProcessException("素材处理失败，请稍后重试", "tmp",
                    "无法创建处理临时文件: " + ex.getMessage());
        }
    }

    private long fileSize(Path path) {
        try {
            return Files.size(path);
        } catch (IOException ex) {
            throw new MediaProcessException("原始文件不存在或已被删除", "stat",
                    "无法读取源文件大小: " + ex.getMessage());
        }
    }

    private long requireNonEmpty(Path path, String stage, String userMessage, String stderrTail) {
        try {
            if (!Files.isRegularFile(path) || Files.size(path) <= 0) {
                throw new MediaProcessException(userMessage, stage, "output missing or empty", stderrTail);
            }
            return Files.size(path);
        } catch (IOException ex) {
            throw new MediaProcessException(userMessage, stage, "output stat failed: " + ex.getMessage(),
                    stderrTail);
        }
    }

    private int[] identify(String identifyBinary, Path file, int timeoutSeconds, String stage) {
        ExternalCommandRunner.Result result = commandRunner.run(
                MediaCommandBuilder.imageIdentifyCommand(identifyBinary, file),
                Math.max(10, Math.min(timeoutSeconds, 60)), stage);
        if (result.timedOut() || result.exitCode() != 0) {
            throw new MediaProcessException("图片处理结果校验失败，请稍后重试", stage,
                    "identify timedOut=" + result.timedOut() + " exit=" + result.exitCode(), result.stderrTail());
        }
        try {
            return MediaProbeParser.parseIdentifyDimensions(result.stdout());
        } catch (IllegalArgumentException ex) {
            throw new MediaProcessException("图片处理结果校验失败，请稍后重试", stage, ex.getMessage(),
                    result.stderrTail());
        }
    }

    /** 原图尺寸探测失败不致命：仅用于“保留原文件”判定，失败时按需压缩处理（不用原图）。 */
    private int[] tryIdentify(String identifyBinary, Path file, int timeoutSeconds) {
        try {
            return identify(identifyBinary, file, timeoutSeconds, "identify-source");
        } catch (RuntimeException ex) {
            log.warn("原图尺寸探测失败，将不启用保留原文件策略: {}", ex.getMessage());
            return null;
        }
    }

    static boolean withinVideoLimits(int width, int height, int maxLongEdge, int maxShortEdge) {
        if (width <= 0 || height <= 0) {
            return false;
        }
        if (height > width) {
            return width <= maxShortEdge && height <= maxLongEdge;
        }
        return width <= maxLongEdge && height <= maxShortEdge;
    }

    private void deleteQuietly(Path file) {
        if (file == null) {
            return;
        }
        try {
            Files.deleteIfExists(file);
        } catch (IOException ignored) {
            // 临时文件清理失败不影响主流程
        }
    }
}
