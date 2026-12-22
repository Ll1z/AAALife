package com.aaalife.service;

/**
 * ffprobe 解析结果（第一路视频流 + 是否存在音轨 + 时长/帧率）。
 *
 * @param width      视频流宽度（像素，ffprobe 原始值）
 * @param height     视频流高度（像素）
 * @param fps        源帧率（avg_frame_rate 优先，回退 r_frame_rate；无法解析为 0）
 * @param durationMs 时长（毫秒）；ffprobe 无时长字段时为 null
 * @param hasAudio   是否存在音频流
 */
public record VideoProbe(int width, int height, double fps, Long durationMs, boolean hasAudio) {
}
