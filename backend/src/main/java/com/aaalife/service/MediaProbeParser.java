package com.aaalife.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.Locale;

/**
 * 第 4 期外部工具输出解析（纯逻辑，可单测）：
 * - ffprobe JSON → {@link VideoProbe}；
 * - ImageMagick identify 的 "宽 高" 多行输出 → 第一帧宽高。
 */
public final class MediaProbeParser {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private MediaProbeParser() {
    }

    /**
     * 解析 ffprobe `-print_format json -show_format -show_streams` 输出。
     * 取第一路非封面视频流；封面（disposition.attached_pic=1）只在没有普通视频流时兜底。
     *
     * @throws IllegalArgumentException 输出为空/非法/没有可用视频流/宽高非法
     */
    public static VideoProbe parseVideoProbe(String json) {
        if (json == null || json.isBlank()) {
            throw new IllegalArgumentException("empty ffprobe output");
        }
        JsonNode root;
        try {
            root = MAPPER.readTree(json);
        } catch (Exception ex) {
            throw new IllegalArgumentException("invalid ffprobe JSON", ex);
        }
        if (root == null || !root.isObject()) {
            throw new IllegalArgumentException("ffprobe JSON is not an object");
        }
        JsonNode streams = root.path("streams");
        if (!streams.isArray()) {
            throw new IllegalArgumentException("ffprobe JSON missing streams");
        }
        JsonNode video = null;
        JsonNode fallbackVideo = null;
        boolean hasAudio = false;
        String firstAudioCodec = null;
        for (JsonNode stream : streams) {
            String codecType = stream.path("codec_type").asText("");
            if ("audio".equals(codecType)) {
                hasAudio = true;
                if (firstAudioCodec == null) {
                    firstAudioCodec = lower(stream.path("codec_name").asText(""));
                }
                continue;
            }
            if (!"video".equals(codecType)) {
                continue;
            }
            if (fallbackVideo == null) {
                fallbackVideo = stream;
            }
            boolean attachedPic = stream.path("disposition").path("attached_pic").asInt(0) == 1;
            if (!attachedPic && video == null) {
                video = stream;
            }
        }
        if (video == null) {
            video = fallbackVideo;
        }
        if (video == null) {
            throw new IllegalArgumentException("no video stream");
        }
        int width = video.path("width").asInt(0);
        int height = video.path("height").asInt(0);
        if (width <= 0 || height <= 0) {
            throw new IllegalArgumentException("invalid video dimensions: " + width + "x" + height);
        }
        double fps = parseFps(video.path("avg_frame_rate").asText(""));
        if (fps <= 0) {
            fps = parseFps(video.path("r_frame_rate").asText(""));
        }
        Long durationMs = parseDurationMs(root.path("format").path("duration").asText(null));
        if (durationMs == null) {
            durationMs = parseDurationMs(video.path("duration").asText(null));
        }
        String videoCodec = lower(video.path("codec_name").asText(""));
        String pixFmt = lower(video.path("pix_fmt").asText(""));
        return new VideoProbe(width, height, fps, durationMs, hasAudio, videoCodec, pixFmt,
                hasAudio ? firstAudioCodec : null);
    }

    private static String lower(String value) {
        return value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
    }

    /** 解析 "30000/1001" 形式的帧率；非法/0/负数返回 0。 */
    public static double parseFps(String rate) {
        if (rate == null || rate.isBlank()) {
            return 0;
        }
        String value = rate.trim();
        try {
            int slash = value.indexOf('/');
            double result;
            if (slash >= 0) {
                double numerator = Double.parseDouble(value.substring(0, slash).trim());
                double denominator = Double.parseDouble(value.substring(slash + 1).trim());
                if (denominator == 0) {
                    return 0;
                }
                result = numerator / denominator;
            } else {
                result = Double.parseDouble(value);
            }
            return Double.isFinite(result) && result > 0 ? result : 0;
        } catch (NumberFormatException ex) {
            return 0;
        }
    }

    /** 解析 ffprobe 的秒数字符串为毫秒；缺失/非法/≤0 返回 null。 */
    public static Long parseDurationMs(String seconds) {
        if (seconds == null || seconds.isBlank()) {
            return null;
        }
        try {
            double value = Double.parseDouble(seconds.trim());
            if (!Double.isFinite(value) || value <= 0) {
                return null;
            }
            return Math.round(value * 1000.0);
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    /**
     * 解析 `identify -format "%w %h\n"` 的输出：动图会有多行，取第一帧的宽高。
     *
     * @throws IllegalArgumentException 输出为空/格式不合法/宽高 ≤0
     */
    public static int[] parseIdentifyDimensions(String stdout) {
        if (stdout == null || stdout.isBlank()) {
            throw new IllegalArgumentException("empty identify output");
        }
        for (String line : stdout.split("\\R")) {
            String trimmed = line.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            String[] parts = trimmed.split("\\s+");
            if (parts.length < 2) {
                continue;
            }
            try {
                int width = Integer.parseInt(parts[0]);
                int height = Integer.parseInt(parts[1]);
                if (width > 0 && height > 0) {
                    return new int[]{width, height};
                }
            } catch (NumberFormatException ignored) {
                // 尝试下一行
            }
        }
        throw new IllegalArgumentException("invalid identify output: " + stdout);
    }
}
