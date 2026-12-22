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
}
