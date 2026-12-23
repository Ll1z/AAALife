package com.aaalife.service;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 第 4 期图片/视频处理命令构建（纯函数，便于单测；不依赖本机是否安装 ffmpeg/ImageMagick）。
 *
 * <p>安全：所有命令以参数列表传给 ProcessBuilder，绝不拼 shell 字符串；路径均为服务端绝对路径。</p>
 */
public final class MediaCommandBuilder {

    /** 第 4b 期封面：宽高上限 640（等比、不放大）；JPEG 质量约 82；目标体积 <100KB。 */
    public static final int COVER_MAX_EDGE = 640;
    public static final int COVER_JPEG_QUALITY = 82;
    /** ffmpeg mjpeg 的 -q:v（2 最高、31 最低；3 约对应质量 ~82）。 */
    public static final String COVER_VIDEO_QFACTOR = "3";

    private MediaCommandBuilder() {
    }

    /** 视频目标尺寸：横屏/方形 max long×short；竖屏 max short×long；只缩不放；宽高向下取偶数（H.264 yuv420p 要求）。 */
    public record VideoTarget(int width, int height, boolean scaled) {
    }

    // ------------------------------------------------------------------ 图片（ImageMagick）

    /**
     * 图片压缩：保留原格式（由输出后缀决定）；auto-orient 后按长边 maxEdge 只缩不放；去 EXIF；按格式设质量。
     */
    public static List<String> imageConvertCommand(String convertBinary, Path source, Path target,
                                                   String extension, int maxEdge, int jpegQuality,
                                                   int webpQuality) {
        String ext = extension == null ? "" : extension.toLowerCase(Locale.ROOT);
        List<String> cmd = new ArrayList<>();
        cmd.add(convertBinary);
        cmd.add(source.toAbsolutePath().toString());
        cmd.add("-auto-orient");
        if ("gif".equals(ext)) {
            // 处理帧间差分/处置方式，再对每帧应用缩放
            cmd.add("-coalesce");
        }
        cmd.add("-resize");
        cmd.add(maxEdge + "x" + maxEdge + ">");
        cmd.add("-strip");
        switch (ext) {
            case "jpg", "jpeg" -> {
                cmd.add("-quality");
                cmd.add(String.valueOf(jpegQuality));
            }
            case "webp" -> {
                cmd.add("-quality");
                cmd.add(String.valueOf(webpQuality));
            }
            case "png" -> {
                // PNG 最高 zlib 压缩级别（仍有损？无损，只是更慢/更小）
                cmd.add("-define");
                cmd.add("png:compression-level=9");
            }
            case "gif" -> {
                cmd.add("-layers");
                cmd.add("Optimize");
            }
            default -> {
                // 未知格式（理论上不会出现）：保持基础压缩参数
            }
        }
        cmd.add(target.toAbsolutePath().toString());
        return cmd;
    }

    /** identify 只读宽高（动图取第一帧；-ping 避免解码整图）。 */
    public static List<String> imageIdentifyCommand(String identifyBinary, Path file) {
        List<String> cmd = new ArrayList<>();
        cmd.add(identifyBinary);
        cmd.add("-ping");
        cmd.add("-format");
        cmd.add("%w %h\n");
        cmd.add(file.toAbsolutePath().toString());
        return cmd;
    }

    // ------------------------------------------------------------------ 视频（ffprobe / ffmpeg）

    public static List<String> videoProbeCommand(String ffprobeBinary, Path file) {
        List<String> cmd = new ArrayList<>();
        cmd.add(ffprobeBinary);
        cmd.add("-v");
        cmd.add("error");
        cmd.add("-print_format");
        cmd.add("json");
        cmd.add("-show_format");
        cmd.add("-show_streams");
        cmd.add(file.toAbsolutePath().toString());
        return cmd;
    }

    /**
     * 视频目标尺寸（见 {@link #targetForVideo}）。返回的 scaled=false 表示无需 scale 滤镜。
     */
    public static VideoTarget targetForVideo(int width, int height, int maxLongEdge, int maxShortEdge) {
        if (width <= 0 || height <= 0) {
            return new VideoTarget(Math.max(1, width), Math.max(1, height), false);
        }
        boolean portrait = height > width;
        int maxWidth = portrait ? maxShortEdge : maxLongEdge;
        int maxHeight = portrait ? maxLongEdge : maxShortEdge;
        double scale = Math.min(1.0, Math.min((double) maxWidth / width, (double) maxHeight / height));
        int targetWidth = Math.max(1, (int) Math.floor(width * scale));
        int targetHeight = Math.max(1, (int) Math.floor(height * scale));
        // H.264 yuv420p 要求宽高为偶数：向下取偶（绝不向上，避免放大）
        if (targetWidth > 2 && (targetWidth & 1) == 1) {
            targetWidth -= 1;
        }
        if (targetHeight > 2 && (targetHeight & 1) == 1) {
            targetHeight -= 1;
        }
        targetWidth = Math.min(targetWidth, width);
        targetHeight = Math.min(targetHeight, height);
        boolean scaled = targetWidth != width || targetHeight != height;
        return new VideoTarget(targetWidth, targetHeight, scaled);
    }

    /** 尺寸是否已在给定上限内（横屏/方形 max long×short；竖屏 max short×long）。供 remux 判定与 probe 校验复用。 */
    public static boolean fitsWithin(int width, int height, int maxLongEdge, int maxShortEdge) {
        if (width <= 0 || height <= 0) {
            return false;
        }
        if (height > width) {
            return width <= maxShortEdge && height <= maxLongEdge;
        }
        return width <= maxLongEdge && height <= maxShortEdge;
    }

    /**
     * 视频转码：H.264 High / yuv420p / CRF 25 / preset medium；仅源 fps > maxFps 时加 fps=maxFps；
     * 仅存在音轨时映射并转 AAC 128k/48kHz/2ch；faststart；去元数据；输出 MP4。
     */
    public static List<String> videoTranscodeCommand(String ffmpegBinary, Path source, Path target,
                                                     VideoProbe probe, int maxLongEdge, int maxShortEdge,
                                                     int maxFps, int crf, String preset, String audioBitrate) {
        List<String> cmd = new ArrayList<>();
        cmd.add(ffmpegBinary);
        cmd.add("-nostdin");
        cmd.add("-y");
        cmd.add("-hide_banner");
        cmd.add("-loglevel");
        cmd.add("error");
        cmd.add("-i");
        cmd.add(source.toAbsolutePath().toString());
        cmd.add("-map");
        cmd.add("0:v:0");
        if (probe.hasAudio()) {
            // ? 允许缺失音轨时不报错；有音轨时映射第一路音频
            cmd.add("-map");
            cmd.add("0:a:0?");
        }

        VideoTarget videoTarget = targetForVideo(probe.width(), probe.height(), maxLongEdge, maxShortEdge);
        List<String> filters = new ArrayList<>();
        if (videoTarget.scaled()) {
            filters.add("scale=" + videoTarget.width() + ":" + videoTarget.height());
        }
        if (probe.fps() > maxFps) {
            // 仅当源帧率 > 上限时降帧；24fps 等低帧率不升帧
            filters.add("fps=" + maxFps);
        }
        if (!filters.isEmpty()) {
            cmd.add("-vf");
            cmd.add(String.join(",", filters));
        }

        cmd.add("-c:v");
        cmd.add("libx264");
        cmd.add("-preset");
        cmd.add(preset);
        cmd.add("-crf");
        cmd.add(String.valueOf(crf));
        cmd.add("-profile:v");
        cmd.add("high");
        cmd.add("-pix_fmt");
        cmd.add("yuv420p");

        if (probe.hasAudio()) {
            cmd.add("-c:a");
            cmd.add("aac");
            cmd.add("-b:a");
            cmd.add(audioBitrate);
            cmd.add("-ar");
            cmd.add("48000");
            cmd.add("-ac");
            cmd.add("2");
        } else {
            cmd.add("-an");
        }

        cmd.add("-movflags");
        cmd.add("+faststart");
        cmd.add("-map_metadata");
        cmd.add("-1");
        cmd.add("-map_chapters");
        cmd.add("-1");
        cmd.add(target.toAbsolutePath().toString());
        return cmd;
    }

    /** 上传原文件名扩展名改为 .mp4（如 demo.webm → demo.mp4；无扩展名则追加 .mp4）。 */
    public static String originalNameToMp4(String originalName) {
        String name = originalName == null ? "" : originalName.strip();
        if (name.isEmpty()) {
            return "unnamed.mp4";
        }
        int dot = name.lastIndexOf('.');
        String base = dot > 0 ? name.substring(0, dot) : name;
        if (base.isBlank()) {
            return "unnamed.mp4";
        }
        // 原文件名校验时最多 255 字符且带扩展名；替换成更短的 .mp4 不会超长
        return base + ".mp4";
    }

    // ------------------------------------------------------------------ 第 4b 期：main 不重编码（remux copy）

    /**
     * main 是否可直接 remux（不重编码）：
     * H.264 + yuv420p（8-bit 4:2:0）+ 尺寸已在 1080p 上限内 + 平均 fps ≤ maxFps + 音频为 AAC 或没有音轨。
     * fps 无法解析（0）时保守走转码。
     */
    public static boolean canRemuxMain(VideoProbe probe, int maxLongEdge, int maxShortEdge, int maxFps) {
        if (probe == null || probe.width() <= 0 || probe.height() <= 0) {
            return false;
        }
        if (!probe.isH264Yuv420p() || !probe.isAacOrNoAudio()) {
            return false;
        }
        if (!fitsWithin(probe.width(), probe.height(), maxLongEdge, maxShortEdge)) {
            return false;
        }
        return probe.fps() > 0 && probe.fps() <= maxFps + 1e-6;
    }

    /**
     * remux 主文件：`ffmpeg -y -nostdin -i src -map 0:v:0 -map 0:a:0? -c copy -movflags +faststart -map_metadata -1 out.mp4`。
     * 视频/音频均 copy，不重编码；仅重封装为 MP4 并 faststart。
     */
    public static List<String> videoRemuxCommand(String ffmpegBinary, Path source, Path target) {
        List<String> cmd = new ArrayList<>();
        cmd.add(ffmpegBinary);
        cmd.add("-nostdin");
        cmd.add("-y");
        cmd.add("-hide_banner");
        cmd.add("-loglevel");
        cmd.add("error");
        cmd.add("-i");
        cmd.add(source.toAbsolutePath().toString());
        cmd.add("-map");
        cmd.add("0:v:0");
        cmd.add("-map");
        cmd.add("0:a:0?");
        cmd.add("-c");
        cmd.add("copy");
        cmd.add("-movflags");
        cmd.add("+faststart");
        cmd.add("-map_metadata");
        cmd.add("-1");
        cmd.add("-map_chapters");
        cmd.add("-1");
        cmd.add(target.toAbsolutePath().toString());
        return cmd;
    }

    // ------------------------------------------------------------------ 第 4b 期：播放版复用 / 720p ≈1.5Mbps

    /** 总码率（bps）= file_size * 8 * 1000 / duration_ms；时长未知/≤0 返回 0。 */
    public static long totalBitrateBps(long fileSize, Long durationMs) {
        if (fileSize <= 0 || durationMs == null || durationMs <= 0) {
            return 0L;
        }
        return fileSize * 8000L / durationMs;
    }

    /**
     * 播放版是否复用 main：main 已在 720p 以内（横/竖短边≤720、长边≤1280；不放大；宽高 even）
     * 且 main 总码率 ≤ reuseMaxBps（默认 1,500,000 bps）。复用时 playback_key=storage_key，不再编码。
     */
    public static boolean canReusePlayback(int width, int height, long mainFileSize, Long durationMs,
                                           int maxLongEdge, int maxShortEdge, long reuseMaxBps) {
        if (width <= 0 || height <= 0 || (width & 1) == 1 || (height & 1) == 1) {
            return false;
        }
        if (!fitsWithin(width, height, maxLongEdge, maxShortEdge)) {
            return false;
        }
        long bps = totalBitrateBps(mainFileSize, durationMs);
        return bps > 0 && bps <= reuseMaxBps;
    }

    /** 解析 "1300k"/"1500k"/"3000000"/"1.5m" 等码率字符串为 bps；非法返回 0。 */
    public static long parseBitrateBps(String value) {
        if (value == null || value.isBlank()) {
            return 0L;
        }
        String v = value.trim().toLowerCase(Locale.ROOT);
        long multiplier = 1L;
        if (v.endsWith("k")) {
            multiplier = 1000L;
            v = v.substring(0, v.length() - 1).trim();
        } else if (v.endsWith("m")) {
            multiplier = 1000_000L;
            v = v.substring(0, v.length() - 1).trim();
        }
        try {
            double parsed = Double.parseDouble(v);
            if (!Double.isFinite(parsed) || parsed <= 0) {
                return 0L;
            }
            return Math.round(parsed * multiplier);
        } catch (NumberFormatException ex) {
            return 0L;
        }
    }

    /** 播放版码率是否“合理”：总码率 >0 且 ≤ max(2×maxrate, 1.6Mbps 的保守上界)。用于 probe 校验，异常则 best-effort 降级。 */
    public static boolean isReasonablePlaybackBitrate(long playbackSize, Long durationMs, long maxRateBps) {
        long bps = totalBitrateBps(playbackSize, durationMs);
        if (bps <= 0) {
            return false;
        }
        long upper = Math.max(1_600_000L, maxRateBps * 2L);
        return bps <= upper;
    }

    /**
     * 720p 默认播放版（从 main 生成）：H.264 High/yuv420p/CRF 无（单遍 ABR）：
     * `-b:v 1300k -maxrate 1500k -bufsize 3000k -preset veryfast`；AAC 128k/48k/2ch（仅有音轨）；
     * 目标 1280x720（竖屏 720x1280）；源 fps>30 才 fps=30；faststart、去元数据。
     */
    public static List<String> videoPlaybackCommand(String ffmpegBinary, Path mainSource, Path target,
                                                    VideoProbe mainProbe, int maxLongEdge, int maxShortEdge,
                                                    int maxFps, String videoBitrate, String maxRate,
                                                    String bufsize, String preset, String audioBitrate) {
        List<String> cmd = new ArrayList<>();
        cmd.add(ffmpegBinary);
        cmd.add("-nostdin");
        cmd.add("-y");
        cmd.add("-hide_banner");
        cmd.add("-loglevel");
        cmd.add("error");
        cmd.add("-i");
        cmd.add(mainSource.toAbsolutePath().toString());
        cmd.add("-map");
        cmd.add("0:v:0");
        if (mainProbe.hasAudio()) {
            cmd.add("-map");
            cmd.add("0:a:0?");
        }

        VideoTarget videoTarget = targetForVideo(mainProbe.width(), mainProbe.height(), maxLongEdge, maxShortEdge);
        List<String> filters = new ArrayList<>();
        if (videoTarget.scaled()) {
            filters.add("scale=" + videoTarget.width() + ":" + videoTarget.height());
        }
        if (mainProbe.fps() > maxFps) {
            filters.add("fps=" + maxFps);
        }
        if (!filters.isEmpty()) {
            cmd.add("-vf");
            cmd.add(String.join(",", filters));
        }

        cmd.add("-c:v");
        cmd.add("libx264");
        cmd.add("-preset");
        cmd.add(preset);
        cmd.add("-b:v");
        cmd.add(videoBitrate);
        cmd.add("-maxrate");
        cmd.add(maxRate);
        cmd.add("-bufsize");
        cmd.add(bufsize);
        cmd.add("-profile:v");
        cmd.add("high");
        cmd.add("-pix_fmt");
        cmd.add("yuv420p");

        if (mainProbe.hasAudio()) {
            cmd.add("-c:a");
            cmd.add("aac");
            cmd.add("-b:a");
            cmd.add(audioBitrate);
            cmd.add("-ar");
            cmd.add("48000");
            cmd.add("-ac");
            cmd.add("2");
        } else {
            cmd.add("-an");
        }

        cmd.add("-movflags");
        cmd.add("+faststart");
        cmd.add("-map_metadata");
        cmd.add("-1");
        cmd.add("-map_chapters");
        cmd.add("-1");
        cmd.add(target.toAbsolutePath().toString());
        return cmd;
    }

    // ------------------------------------------------------------------ 第 4b 期：封面

    /** 视频封面的抽帧时间（秒）：约 min(1.0s, duration/3)。 */
    public static double coverTimestampSeconds(Long durationMs) {
        if (durationMs == null || durationMs <= 0) {
            return 0.0;
        }
        return Math.min(1.0, durationMs / 1000.0 / 3.0);
    }

    /**
     * 视频封面：从 main 在约 min(1.0s, duration/3) 抽 1 帧，JPEG（q:v≈82），输出到 target 宽高（由调用方用 640 上限算好）。
     */
    public static List<String> videoCoverCommand(String ffmpegBinary, Path video, Path cover,
                                                 double timestampSeconds, int targetWidth, int targetHeight) {
        List<String> cmd = new ArrayList<>();
        cmd.add(ffmpegBinary);
        cmd.add("-nostdin");
        cmd.add("-y");
        cmd.add("-hide_banner");
        cmd.add("-loglevel");
        cmd.add("error");
        cmd.add("-ss");
        cmd.add(String.format(Locale.ROOT, "%.3f", Math.max(0.0, timestampSeconds)));
        cmd.add("-i");
        cmd.add(video.toAbsolutePath().toString());
        cmd.add("-map");
        cmd.add("0:v:0");
        cmd.add("-frames:v");
        cmd.add("1");
        cmd.add("-update");
        cmd.add("1");
        cmd.add("-an");
        cmd.add("-vf");
        cmd.add("scale=" + targetWidth + ":" + targetHeight);
        cmd.add("-c:v");
        cmd.add("mjpeg");
        cmd.add("-q:v");
        cmd.add(COVER_VIDEO_QFACTOR);
        cmd.add("-map_metadata");
        cmd.add("-1");
        cmd.add("-f");
        cmd.add("image2");
        cmd.add(cover.toAbsolutePath().toString());
        return cmd;
    }

    /**
     * 图片封面：从 main（压缩后产物或保留的原图）生成 640 上限 JPEG；auto-orient、透明图白底 flatten、
     * GIF 取第一帧（输入加 [0]）、去元数据、quality≈82。
     */
    public static List<String> imageCoverCommand(String convertBinary, Path mainImage, String extension,
                                                 Path cover, int maxEdge, int jpegQuality) {
        String ext = extension == null ? "" : extension.toLowerCase(Locale.ROOT);
        String input = mainImage.toAbsolutePath().toString();
        if ("gif".equals(ext)) {
            input = input + "[0]";
        }
        List<String> cmd = new ArrayList<>();
        cmd.add(convertBinary);
        cmd.add(input);
        cmd.add("-auto-orient");
        cmd.add("-resize");
        cmd.add(maxEdge + "x" + maxEdge + ">");
        cmd.add("-background");
        cmd.add("white");
        cmd.add("-alpha");
        cmd.add("remove");
        cmd.add("-alpha");
        cmd.add("off");
        cmd.add("-strip");
        cmd.add("-quality");
        cmd.add(String.valueOf(jpegQuality));
        cmd.add(cover.toAbsolutePath().toString());
        return cmd;
    }
}
