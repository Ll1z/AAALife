package com.aaalife.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.List;

/**
 * 应用配置（application.yml 中 app.* 前缀；值来自仓库根 .env 或真实环境变量）。
 * 不包含任何敏感信息的默认值；JWT 密钥仅从 JWT_SECRET 读取。
 */
@ConfigurationProperties(prefix = "app")
public record AppProperties(
        Jwt jwt,
        Cookie cookie,
        Cors cors,
        Upload upload,
        Email email,
        Admin admin,
        AdminLogin adminLogin,
        Media media,
        Monitor monitor
) {
    public record Jwt(String secret, long accessTtlSeconds, long refreshTtlSeconds) {
    }

    public record Cookie(boolean secure) {
    }

    public record Cors(List<String> allowedOrigins) {
    }

    public record Upload(String dir, long imageMaxBytes, long videoMaxBytes, int maxBatchCount,
                         String multipartTempDir) {
    }

    public record Email(boolean smtpEnabled, String from, long codeTtlSeconds, long codeCooldownSeconds,
                        int codeMaxAttempts, String feedbackEmail) {
    }

    public record Admin(String username, String password, String nickname, String email) {
    }

    /**
     * 管理员登录内存限流（docs/13 §1.3；环境变量 ADMIN_LOGIN_*）：
     * 单键默认 5 次失败、账号级（跨 IP）默认 20 次失败、窗口 900 秒、锁定 900 秒。
     */
    public record AdminLogin(int maxAttempts, int globalMaxAttempts, long windowSeconds, long lockSeconds) {
    }

    /**
     * 第 4 期媒体压缩/转码流水线（环境变量 MEDIA_*）。
     * processingEnabled=false 为 legacy 兼容模式：上传直接 READY，不启动 worker。
     */
    public record Media(boolean processingEnabled, String ffmpeg, String ffprobe, String convert,
                        String identify, int imageMaxEdge, int videoMaxLongEdge, int videoMaxShortEdge,
                        int videoMaxFps, int videoCrf, String videoPreset, String videoAudioBitrate,
                        int imageJpegQuality, int imageWebpQuality, long processPollMs,
                        int imageTimeoutSeconds, int videoTimeoutSeconds, String processTmpDir,
                        int videoPlaybackMaxLongEdge, int videoPlaybackMaxShortEdge,
                        String videoPlaybackVideoBitrate, String videoPlaybackMaxrate,
                        String videoPlaybackBufsize, String videoPlaybackAudioBitrate,
                        String videoPlaybackPreset, long videoPlaybackReuseMaxBps) {
    }

    /** 第 4 期服务器资源监控与存储/流量告警（环境变量 TRAFFIC_STATE_FILE / STORAGE_* / TRAFFIC_* / ALERT_*）。 */
    public record Monitor(String trafficStateFile, double storageWarnPercent, double storageCriticalPercent,
                          double trafficWarnPercent, double trafficCriticalPercent, String alertEmail,
                          int alertCooldownMinutes, long alertCheckIntervalMs) {
    }
}
