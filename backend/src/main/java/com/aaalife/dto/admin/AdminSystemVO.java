package com.aaalife.dto.admin;

import com.fasterxml.jackson.annotation.JsonPropertyOrder;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 第 4 期：管理员服务器资源 + 存储/流量阈值/告警（GET /api/admin/system，只读、no-store）。
 * 字段可多不可少；不包含磁盘路径、环境变量、密钥等敏感信息。
 */
@JsonPropertyOrder({"generatedAt", "serverCount", "server", "memory", "storage", "traffic", "thresholds", "alerts"})
public record AdminSystemVO(
        LocalDateTime generatedAt,
        int serverCount,
        ServerInfo server,
        MemoryInfo memory,
        StorageInfo storage,
        TrafficInfo traffic,
        Thresholds thresholds,
        List<Alert> alerts
) {

    @JsonPropertyOrder({"hostname", "os", "kernel", "architecture", "cpuModel", "cpuCores", "loadAverage",
            "uptimeSeconds", "javaVersion", "appVersion"})
    public record ServerInfo(
            String hostname,
            String os,
            String kernel,
            String architecture,
            String cpuModel,
            int cpuCores,
            List<Double> loadAverage,
            long uptimeSeconds,
            String javaVersion,
            String appVersion
    ) {
    }

    @JsonPropertyOrder({"totalBytes", "usedBytes", "availableBytes", "usedPercent",
            "swapTotalBytes", "swapUsedBytes", "swapUsedPercent"})
    public record MemoryInfo(
            long totalBytes,
            long usedBytes,
            long availableBytes,
            double usedPercent,
            long swapTotalBytes,
            long swapUsedBytes,
            double swapUsedPercent
    ) {
    }

    @JsonPropertyOrder({"totalBytes", "usedBytes", "freeBytes", "usedPercent", "uploadsBytes", "uploadsFiles"})
    public record StorageInfo(
            long totalBytes,
            long usedBytes,
            long freeBytes,
            double usedPercent,
            long uploadsBytes,
            long uploadsFiles
    ) {
    }

    /**
     * 流量来自 TRAFFIC_STATE_FILE（默认 /opt/banmu/state/traffic.json，由 lead 的采集脚本写入）。
     * 文件不存在/不可解析：available=false，数值 0、时间为 null、source=null（note 说明原因）。
     */
    @JsonPropertyOrder({"available", "usedBytes", "quotaBytes", "remainingBytes", "usedPercent",
            "cycleStart", "cycleEnd", "measuredAt", "source", "note"})
    public record TrafficInfo(
            boolean available,
            Long usedBytes,
            Long quotaBytes,
            Long remainingBytes,
            Double usedPercent,
            String cycleStart,
            String cycleEnd,
            String measuredAt,
            String source,
            String note
    ) {
    }

    @JsonPropertyOrder({"storageWarnPercent", "storageCriticalPercent", "trafficWarnPercent", "trafficCriticalPercent"})
    public record Thresholds(
            double storageWarnPercent,
            double storageCriticalPercent,
            double trafficWarnPercent,
            double trafficCriticalPercent
    ) {
    }

    @JsonPropertyOrder({"key", "level", "title", "message", "percent", "thresholdPercent", "remainingBytes"})
    public record Alert(
            String key,
            String level,
            String title,
            String message,
            double percent,
            double thresholdPercent,
            Long remainingBytes
    ) {
    }
}
