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
import java.util.Locale;

/**
 * 第 4 期 + 4b 媒体处理核心（不碰数据库/不移动 storage_key 文件，便于 worker 做状态与并发控制）：
 *
 * <ul>
 *   <li>图片：ImageMagick convert（保留格式/auto-orient/长边 1920 只缩不放/去 EXIF/按格式质量），
 *       identify 校验输出宽高；原图本就在上限内且压缩产物更大时保留原文件（只存一份）；
 *       另从 main 生成 640 上限 JPEG 封面（白底 flatten / GIF 第一帧），封面失败 best-effort 降级。</li>
 *   <li>视频：ffprobe 取宽高/fps/时长/音轨/编码/pix_fmt；
 *       <b>main</b>：H.264+yuv420p+≤1080p+avg fps≤30+AAC/无音轨 → 仅 remux copy（faststart 成 MP4）；
 *       否则走既有 1080p CRF25/H.264 High/yuv420p/AAC128/30fps 转码；
 *       <b>playback</b>：main 已 ≤720p（1280x720/竖屏 720x1280、even）且总码率 ≤1.5Mbps → 复用 main（不额外编码）；
 *       否则由 main 生成 720p ≈1.5Mbps 播放版（b:v 1300k / maxrate 1500k / bufsize 3000k / veryfast / AAC128k）；
 *       <b>cover</b>：从 main 在约 min(1.0s, duration/3) 抽 1 帧 → 640 上限 JPEG（q≈82）。
 *       只有 main 失败才抛 {@link MediaProcessException}（worker 标 FAILED）；playback/cover 失败仅 WARN 降级。</li>
 *   <li>输出临时文件统一为 ${MEDIA_PROCESS_TMP_DIR}/banmu-media-*；成功时所有临时产物返回给 worker 落位，
 *       失败时清理。状态仍由 worker 在 main+playback尝试+cover尝试 全部完成后一次写 READY。</li>
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MediaProcessingService {

    private static final String MEDIA_TMP_PREFIX = "banmu-media-";
    private static final String CMD_TMP_PREFIX = "banmu-cmd-";
    private static final long COVER_TARGET_BYTES = 100L * 1024L;

    private final AppProperties appProperties;
    private final ExternalCommandRunner commandRunner;

    /**
     * 主文件输出（outputFile=null 表示保留原文件：原图在上限内且压缩产物更大；否则临时输出由 worker 替换 storage_key）。
     * playback/cover 为 best-effort 结果，null 表示该产物失败/无（video: playback 必尝试，image: 仅 cover）。
     */
    public record Outcome(Path outputFile, boolean replacedFile, long newFileSize, String mimeType,
                          String originalName, Integer width, Integer height, Long durationMs,
                          PlaybackOutcome playback, CoverOutcome cover) {
    }

    /** 播放版结果：reuseMain=true 时无临时文件，playback_key=storage_key；否则 outputFile 为临时 mp4。 */
    public record PlaybackOutcome(Path outputFile, boolean reuseMain, long size, Integer width, Integer height) {
    }

    /** 封面结果：outputFile 为临时 JPEG（image/jpeg）。 */
    public record CoverOutcome(Path outputFile, long size, String mimeType, Integer width, Integer height) {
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
            boolean keepOriginal = originalWithinLimit && outputSize > originalSize;
            Path mainPath;
            Path mainTemp;
            long mainSize;
            if (keepOriginal) {
                deleteQuietly(temp);
                mainPath = source;
                mainTemp = null;
                mainSize = originalSize;
                log.info("图片压缩产物更大，保留原文件 mediaId={} originalSize={} outputSize={} dims={}x{}",
                        media.getId(), originalSize, outputSize, width, height);
            } else {
                mainPath = temp;
                mainTemp = temp;
                mainSize = outputSize;
            }

            // 第 4b 期：图片也从 main 生成 640 上限 JPEG 封面（best-effort）
            CoverOutcome cover = tryGenerateImageCover(media, mainPath, ext, cfg);
            return new Outcome(mainTemp, keepOriginal ? false : true, mainSize, media.getMimeType(),
                    media.getOriginalName(), width, height, null, null, cover);
        } catch (RuntimeException ex) {
            deleteQuietly(temp);
            throw ex;
        }
    }

    /**
     * 图片封面（best-effort）：从 main（压缩产物或保留的原图）生成 640 上限 JPEG；透明图白底 flatten、GIF 取第一帧。
     * 失败/超时/校验不过 → WARN 并返回 null，主文件成功仍 READY。
     */
    private CoverOutcome tryGenerateImageCover(Media media, Path mainPath, String ext, AppProperties.Media cfg) {
        Path temp = newTempFile("cover-" + media.getId(), ".jpg");
        try {
            List<String> cmd = MediaCommandBuilder.imageCoverCommand(cfg.convert(), mainPath, ext, temp,
                    MediaCommandBuilder.COVER_MAX_EDGE, MediaCommandBuilder.COVER_JPEG_QUALITY);
            ExternalCommandRunner.Result result = commandRunner.run(cmd, cfg.imageTimeoutSeconds(), "image-cover");
            if (result.timedOut() || result.exitCode() != 0) {
                throw new MediaProcessException("图片封面生成失败", "cover",
                        "convert exit=" + result.exitCode() + " timedOut=" + result.timedOut(), result.stderrTail());
            }
            long size = requireNonEmpty(temp, "cover", "图片封面生成失败", result.stderrTail());
            int[] dims = identify(cfg.identify(), temp, cfg.imageTimeoutSeconds(), "identify-cover");
            if (dims[0] <= 0 || dims[1] <= 0 || Math.max(dims[0], dims[1]) > MediaCommandBuilder.COVER_MAX_EDGE) {
                throw new MediaProcessException("图片封面校验失败", "cover",
                        "cover dims " + dims[0] + "x" + dims[1]);
            }
            if (size > COVER_TARGET_BYTES) {
                log.warn("图片封面体积超过 100KB 目标 mediaId={} size={}", media.getId(), size);
            }
            log.info("图片封面生成成功 mediaId={} dims={}x{} size={}", media.getId(), dims[0], dims[1], size);
            return new CoverOutcome(temp, size, "image/jpeg", dims[0], dims[1]);
        } catch (MediaProcessException.ProcessingInterruptedException ex) {
            deleteQuietly(temp);
            throw ex;
        } catch (RuntimeException ex) {
            deleteQuietly(temp);
            log.warn("图片封面生成失败（best-effort，素材仍 READY） mediaId={}: {}", media.getId(), ex.getMessage());
            return null;
        }
    }

    // ------------------------------------------------------------------ 视频

    private Outcome processVideo(Media media, Path sourcePath) {
        AppProperties.Media cfg = appProperties.media();
        Path source = sourcePath.toAbsolutePath().normalize();
        long originalSize = fileSize(source);
        long probeTimeout = probeTimeout(cfg);

        VideoProbe probe = probeVideo(source, "probe", "视频信息读取失败，请稍后重试", probeTimeout, cfg);
        boolean remux = MediaCommandBuilder.canRemuxMain(probe, cfg.videoMaxLongEdge(), cfg.videoMaxShortEdge(),
                cfg.videoMaxFps());
        log.info("视频 main 决策 mediaId={} source={}x{}@{}fps codec={} pixFmt={} audio={} audioCodec={} -> {}",
                media.getId(), probe.width(), probe.height(),
                String.format(Locale.ROOT, "%.2f", probe.fps()), probe.videoCodec(), probe.pixFmt(),
                probe.hasAudio(), probe.audioCodec(), remux ? "remux-copy" : "transcode-h264-1080p");

        Path mainTemp = newTempFile("video-" + media.getId(), ".mp4");
        CoverOutcome cover = null;
        try {
            ExternalCommandRunner.Result mainResult;
            if (remux) {
                List<String> cmd = MediaCommandBuilder.videoRemuxCommand(cfg.ffmpeg(), source, mainTemp);
                mainResult = commandRunner.run(cmd, cfg.videoTimeoutSeconds(), "ffmpeg-remux");
                if (mainResult.timedOut()) {
                    throw new MediaProcessException("视频处理超时，请稍后重试", "remux", "remux timed out",
                            mainResult.stderrTail());
                }
                if (mainResult.exitCode() != 0) {
                    throw new MediaProcessException("视频转码失败，请稍后重试", "remux",
                            "remux exit=" + mainResult.exitCode(), mainResult.stderrTail());
                }
            } else {
                List<String> cmd = MediaCommandBuilder.videoTranscodeCommand(cfg.ffmpeg(), source, mainTemp, probe,
                        cfg.videoMaxLongEdge(), cfg.videoMaxShortEdge(), cfg.videoMaxFps(), cfg.videoCrf(),
                        cfg.videoPreset(), cfg.videoAudioBitrate());
                mainResult = commandRunner.run(cmd, cfg.videoTimeoutSeconds(), "ffmpeg");
                if (mainResult.timedOut()) {
                    throw new MediaProcessException("视频处理超时，请稍后重试", "ffmpeg", "ffmpeg timed out",
                            mainResult.stderrTail());
                }
                if (mainResult.exitCode() != 0) {
                    throw new MediaProcessException("视频转码失败，请稍后重试", "ffmpeg",
                            "ffmpeg exit=" + mainResult.exitCode(), mainResult.stderrTail());
                }
            }
            long mainSize = requireNonEmpty(mainTemp, "ffmpeg", "视频转码失败，请稍后重试", mainResult.stderrTail());

            VideoProbe mainProbe = probeVideo(mainTemp, "validate", "视频处理结果校验失败，请稍后重试",
                    probeTimeout, cfg);
            validateMainVideo(mainProbe, probe.hasAudio(), cfg);

            Long durationMs = mainProbe.durationMs() != null ? mainProbe.durationMs() : probe.durationMs();
            String mp4Name = MediaCommandBuilder.originalNameToMp4(media.getOriginalName());

            // 第 4b 期：cover / playback 均 best-effort（失败只 WARN，不影响 READY）；内部会重抛中断
            cover = tryGenerateVideoCover(media, mainTemp, mainProbe, durationMs, cfg);
            PlaybackOutcome playback = tryBuildPlayback(media, mainTemp, mainProbe, mainSize, durationMs, cfg);

            log.info("视频 main 完成 mediaId={} mode={} source={}x{} audio={} -> main={}x{} durationMs={} "
                            + "size={}->{} playback={} cover={}",
                    media.getId(), remux ? "remux" : "transcode", probe.width(), probe.height(), probe.hasAudio(),
                    mainProbe.width(), mainProbe.height(), durationMs, originalSize, mainSize,
                    playback == null ? "none" : (playback.reuseMain() ? "reuse-main" : "encoded"),
                    cover == null ? "none" : "jpeg");
            return new Outcome(mainTemp, true, mainSize, "video/mp4", mp4Name,
                    mainProbe.width(), mainProbe.height(), durationMs, playback, cover);
        } catch (RuntimeException ex) {
            // 中断/异常：清理 main 与已生成但尚未返回给 worker 的 cover 临时文件（playback 自行清理）
            if (cover != null) {
                deleteQuietly(cover.outputFile());
            }
            deleteQuietly(mainTemp);
            throw ex;
        }
    }

    /** main probe 校验：尺寸 ≤1080p、H.264、yuv420p、音轨存在性符合预期且为 AAC、avg fps ≤30（未知 fps 跳过）。 */
    private void validateMainVideo(VideoProbe output, boolean expectedAudio, AppProperties.Media cfg) {
        if (!MediaCommandBuilder.fitsWithin(output.width(), output.height(), cfg.videoMaxLongEdge(),
                cfg.videoMaxShortEdge())) {
            throw new MediaProcessException("视频处理结果校验失败，请稍后重试", "validate",
                    "output " + output.width() + "x" + output.height() + " exceeds limits");
        }
        if (!"h264".equals(output.videoCodec()) || !"yuv420p".equals(output.pixFmt())) {
            throw new MediaProcessException("视频处理结果校验失败，请稍后重试", "validate",
                    "output codec/pixFmt=" + output.videoCodec() + "/" + output.pixFmt());
        }
        if (expectedAudio && !output.hasAudio()) {
            throw new MediaProcessException("视频处理结果校验失败，请稍后重试", "validate",
                    "output lost audio track");
        }
        if (output.hasAudio() && !"aac".equals(output.audioCodec())) {
            throw new MediaProcessException("视频处理结果校验失败，请稍后重试", "validate",
                    "output audio codec=" + output.audioCodec());
        }
        if (output.fps() > 0 && output.fps() > cfg.videoMaxFps() + 0.01) {
            throw new MediaProcessException("视频处理结果校验失败，请稍后重试", "validate",
                    "output fps=" + output.fps() + " exceeds " + cfg.videoMaxFps());
        }
    }

    /**
     * 720p 默认播放版（best-effort）：
     * - main 已 ≤720p（长边≤1280、短边≤720、even）且总码率 file_size*8*1000/duration_ms ≤1.5Mbps → 复用 main；
     * - 否则从 main 生成 720p ABR（1300k/1500k/3000k/veryfast，AAC128k）；失败 WARN 后返回 null（stream 回退 main）。
     */
    private PlaybackOutcome tryBuildPlayback(Media media, Path mainTemp, VideoProbe mainProbe, long mainSize,
                                             Long durationMs, AppProperties.Media cfg) {
        Long dur = durationMs != null ? durationMs : mainProbe.durationMs();
        long mainBps = MediaCommandBuilder.totalBitrateBps(mainSize, dur);
        if (MediaCommandBuilder.canReusePlayback(mainProbe.width(), mainProbe.height(), mainSize, dur,
                cfg.videoPlaybackMaxLongEdge(), cfg.videoPlaybackMaxShortEdge(),
                cfg.videoPlaybackReuseMaxBps())) {
            log.info("播放版复用 main（不再编码） mediaId={} dims={}x{} size={} bps={} reuseMaxBps={}",
                    media.getId(), mainProbe.width(), mainProbe.height(), mainSize, mainBps,
                    cfg.videoPlaybackReuseMaxBps());
            return new PlaybackOutcome(null, true, mainSize, mainProbe.width(), mainProbe.height());
        }

        Path temp = newTempFile("playback-" + media.getId(), ".mp4");
        try {
            List<String> cmd = MediaCommandBuilder.videoPlaybackCommand(cfg.ffmpeg(), mainTemp, temp, mainProbe,
                    cfg.videoPlaybackMaxLongEdge(), cfg.videoPlaybackMaxShortEdge(), cfg.videoMaxFps(),
                    cfg.videoPlaybackVideoBitrate(), cfg.videoPlaybackMaxrate(), cfg.videoPlaybackBufsize(),
                    cfg.videoPlaybackPreset(), cfg.videoPlaybackAudioBitrate());
            ExternalCommandRunner.Result result = commandRunner.run(cmd, cfg.videoTimeoutSeconds(), "ffmpeg-playback");
            if (result.timedOut()) {
                throw new MediaProcessException("播放版生成超时", "playback", "playback timed out",
                        result.stderrTail());
            }
            if (result.exitCode() != 0) {
                throw new MediaProcessException("播放版转码失败", "playback",
                        "playback exit=" + result.exitCode(), result.stderrTail());
            }
            long size = requireNonEmpty(temp, "playback", "播放版转码失败", result.stderrTail());
            VideoProbe playback = probeVideo(temp, "validate-playback", "播放版校验失败", probeTimeout(cfg), cfg);
            validatePlaybackVideo(playback, mainProbe.hasAudio(), cfg);
            Long playbackDuration = playback.durationMs() != null ? playback.durationMs() : dur;
            long maxRateBps = MediaCommandBuilder.parseBitrateBps(cfg.videoPlaybackMaxrate());
            if (!MediaCommandBuilder.isReasonablePlaybackBitrate(size, playbackDuration, maxRateBps)) {
                throw new MediaProcessException("播放版码率超出合理范围", "playback",
                        "size=" + size + " durationMs=" + playbackDuration + " bps="
                                + MediaCommandBuilder.totalBitrateBps(size, playbackDuration));
            }
            log.info("播放版生成成功 mediaId={} dims={}x{} size={} durationMs={} bps={} mainBps={} target={}/{}",
                    media.getId(), playback.width(), playback.height(), size, playbackDuration,
                    MediaCommandBuilder.totalBitrateBps(size, playbackDuration), mainBps,
                    cfg.videoPlaybackVideoBitrate(), cfg.videoPlaybackMaxrate());
            return new PlaybackOutcome(temp, false, size, playback.width(), playback.height());
        } catch (MediaProcessException.ProcessingInterruptedException ex) {
            deleteQuietly(temp);
            throw ex;
        } catch (RuntimeException ex) {
            deleteQuietly(temp);
            log.warn("播放版生成失败（best-effort，stream 回退 main） mediaId={} mainBps={}: {}",
                    media.getId(), mainBps, ex.getMessage());
            return null;
        }
    }

    private void validatePlaybackVideo(VideoProbe output, boolean expectedAudio, AppProperties.Media cfg) {
        if (!MediaCommandBuilder.fitsWithin(output.width(), output.height(),
                cfg.videoPlaybackMaxLongEdge(), cfg.videoPlaybackMaxShortEdge())) {
            throw new MediaProcessException("播放版校验失败", "validate-playback",
                    "output " + output.width() + "x" + output.height() + " exceeds playback limits");
        }
        if (!"h264".equals(output.videoCodec()) || !"yuv420p".equals(output.pixFmt())) {
            throw new MediaProcessException("播放版校验失败", "validate-playback",
                    "output codec/pixFmt=" + output.videoCodec() + "/" + output.pixFmt());
        }
        if (expectedAudio && !output.hasAudio()) {
            throw new MediaProcessException("播放版校验失败", "validate-playback", "output lost audio track");
        }
        if (output.hasAudio() && !"aac".equals(output.audioCodec())) {
            throw new MediaProcessException("播放版校验失败", "validate-playback",
                    "output audio codec=" + output.audioCodec());
        }
        if (output.fps() > 0 && output.fps() > cfg.videoMaxFps() + 0.01) {
            throw new MediaProcessException("播放版校验失败", "validate-playback",
                    "output fps=" + output.fps() + " exceeds " + cfg.videoMaxFps());
        }
    }

    /**
     * 视频封面（best-effort）：从 main 在约 min(1.0s, duration/3) 抽 1 帧 → 640 上限 JPEG（q≈82）。
     * 失败 WARN 后返回 null，主文件成功仍 READY。
     */
    private CoverOutcome tryGenerateVideoCover(Media media, Path mainTemp, VideoProbe mainProbe, Long durationMs,
                                               AppProperties.Media cfg) {
        Path temp = newTempFile("cover-" + media.getId(), ".jpg");
        try {
            long timeout = Math.max(10, Math.min(cfg.videoTimeoutSeconds(), 120));
            double timestamp = MediaCommandBuilder.coverTimestampSeconds(
                    durationMs != null ? durationMs : mainProbe.durationMs());
            MediaCommandBuilder.VideoTarget target = MediaCommandBuilder.targetForVideo(mainProbe.width(),
                    mainProbe.height(), MediaCommandBuilder.COVER_MAX_EDGE, MediaCommandBuilder.COVER_MAX_EDGE);
            List<String> cmd = MediaCommandBuilder.videoCoverCommand(cfg.ffmpeg(), mainTemp, temp, timestamp,
                    target.width(), target.height());
            ExternalCommandRunner.Result result = commandRunner.run(cmd, timeout, "ffmpeg-cover");
            if (result.timedOut() || result.exitCode() != 0) {
                throw new MediaProcessException("视频封面生成失败", "cover",
                        "ffmpeg exit=" + result.exitCode() + " timedOut=" + result.timedOut(),
                        result.stderrTail());
            }
            long size = requireNonEmpty(temp, "cover", "视频封面生成失败", result.stderrTail());
            int[] dims = identify(cfg.identify(), temp, cfg.imageTimeoutSeconds(), "identify-cover");
            if (dims[0] <= 0 || dims[1] <= 0 || Math.max(dims[0], dims[1]) > MediaCommandBuilder.COVER_MAX_EDGE) {
                throw new MediaProcessException("视频封面校验失败", "cover",
                        "cover dims " + dims[0] + "x" + dims[1]);
            }
            if (size > COVER_TARGET_BYTES) {
                log.warn("视频封面体积超过 100KB 目标 mediaId={} size={}", media.getId(), size);
            }
            log.info("视频封面生成成功 mediaId={} at={}s dims={}x{} size={}",
                    media.getId(), String.format(Locale.ROOT, "%.3f", timestamp), dims[0], dims[1], size);
            return new CoverOutcome(temp, size, "image/jpeg", dims[0], dims[1]);
        } catch (MediaProcessException.ProcessingInterruptedException ex) {
            deleteQuietly(temp);
            throw ex;
        } catch (RuntimeException ex) {
            deleteQuietly(temp);
            log.warn("视频封面生成失败（best-effort，素材仍 READY） mediaId={}: {}", media.getId(), ex.getMessage());
            return null;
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

    private long probeTimeout(AppProperties.Media cfg) {
        return Math.max(10, Math.min(cfg.videoTimeoutSeconds(), 120));
    }

    /** ffprobe 并解析；失败抛带安全 userMessage 的 MediaProcessException（中断原样抛出）。 */
    private VideoProbe probeVideo(Path file, String stage, String userMessage, long timeoutSeconds,
                                  AppProperties.Media cfg) {
        ExternalCommandRunner.Result result = commandRunner.run(
                MediaCommandBuilder.videoProbeCommand(cfg.ffprobe(), file), timeoutSeconds, "ffprobe-" + stage);
        if (result.timedOut() || result.exitCode() != 0) {
            throw new MediaProcessException(userMessage, stage,
                    "ffprobe timedOut=" + result.timedOut() + " exit=" + result.exitCode(), result.stderrTail());
        }
        try {
            return MediaProbeParser.parseVideoProbe(result.stdout());
        } catch (IllegalArgumentException ex) {
            throw new MediaProcessException(userMessage, stage, ex.getMessage(), result.stderrTail());
        }
    }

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
        return MediaCommandBuilder.fitsWithin(width, height, maxLongEdge, maxShortEdge);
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
