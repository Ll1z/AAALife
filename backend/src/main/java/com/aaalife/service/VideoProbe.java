package com.aaalife.service;

/**
 * ffprobe 解析结果（第一路视频流 + 是否存在音轨 + 时长/帧率）。
 *
 * @param width      视频流宽度（像素，ffprobe 原始值）
 * @param height     视频流高度（像素）
 * @param fps        源帧率（avg_frame_rate 优先，回退 r_frame_rate；无法解析为 0）
 * @param durationMs 时长（毫秒）；ffprobe 无时长字段时为 null
 * @param hasAudio   是否存在音频流
 * @param videoCodec 第一路视频流 codec_name（小写，如 h264 / hevc；缺失为 ""）
 * @param pixFmt     第一路视频流 pix_fmt（小写，如 yuv420p / yuv420p10le；缺失为 ""）
 * @param audioCodec 第一路音频流 codec_name（小写，如 aac；无音轨为 null）
 */
public record VideoProbe(int width, int height, double fps, Long durationMs, boolean hasAudio,
                         String videoCodec, String pixFmt, String audioCodec) {

    /** main 可 remux 的视频编码条件：H.264 + 8-bit 4:2:0（yuv420p）。 */
    public boolean isH264Yuv420p() {
        return "h264".equals(videoCodec) && "yuv420p".equals(pixFmt);
    }

    /** 音频可为 AAC 或没有音轨（remux 仅映射第一路音频）。 */
    public boolean isAacOrNoAudio() {
        return !hasAudio || "aac".equals(audioCodec);
    }
}
