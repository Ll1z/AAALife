package com.aaalife.service;

import com.aaalife.common.TimeUtils;
import com.aaalife.config.AppProperties;
import com.aaalife.dto.admin.AdminSystemVO;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.net.InetAddress;
import java.nio.file.FileStore;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Stream;

/**
 * 第 4 期服务器资源采集（供 GET /api/admin/system 与告警定时任务复用）：
 * - server：hostname / OS（/etc/os-release）/ 内核 / 架构 / CPU 型号 / 核心 / loadavg / uptime / Java / 应用版本；
 * - memory：/proc/meminfo（MemAvailable 优先）；非 Linux 回退 com.sun.management.OperatingSystemMXBean；
 * - storage：Files.getFileStore(uploadDir) 的 total/usable（used=total-usable，free=usable）；uploads 目录遍历缓存 30s；
 * - traffic：读取 TRAFFIC_STATE_FILE（lead 采集脚本写入），不存在/损坏 → available=false 且数值 0/时间 null；
 * - alerts：按 storage → traffic 顺序由 SystemAlertRules 计算。
 * 不返回磁盘路径、环境变量、密钥；只读。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SystemMonitorService {

    private static final long UPLOADS_CACHE_TTL_MS = 30_000L;

    private final AppProperties appProperties;
    private final ObjectMapper objectMapper;

    @Value("${app.version:1.0.0}")
    private String appVersion;

    private volatile UploadsUsage uploadsUsageCache;

    /**
     * 上传/删除/处理完成/失败后由 MediaService / MediaProcessingWorker 调用，使 uploads 统计立即反映最新文件
     * （30s 缓存仅用于高频读取时避免重复遍历目录；写路径主动失效，避免管理台看到陈旧计数）。
     */
    public void invalidateUploadsUsageCache() {
        uploadsUsageCache = null;
    }

    private record UploadsUsage(long bytes, long files, long computedAt) {
    }

    public AdminSystemVO getSystem() {
        LocalDateTime now = TimeUtils.now();
        AdminSystemVO.ServerInfo server = readServerInfo();
        AdminSystemVO.MemoryInfo memory = readMemory();
        AdminSystemVO.StorageInfo storage = readStorage();
        AdminSystemVO.TrafficInfo traffic = readTraffic();
        AdminSystemVO.Thresholds thresholds = currentThresholds();
        List<AdminSystemVO.Alert> alerts = SystemAlertRules.evaluate(
                storage.usedPercent(), storage.freeBytes(), traffic.available(), traffic.usedPercent(),
                traffic.remainingBytes(), thresholds);
        return new AdminSystemVO(now, 1, server, memory, storage, traffic, thresholds, alerts);
    }

    public AdminSystemVO.Thresholds currentThresholds() {
        AppProperties.Monitor monitor = appProperties.monitor();
        return new AdminSystemVO.Thresholds(monitor.storageWarnPercent(), monitor.storageCriticalPercent(),
                monitor.trafficWarnPercent(), monitor.trafficCriticalPercent());
    }

    // ------------------------------------------------------------------ server

    private AdminSystemVO.ServerInfo readServerInfo() {
        String hostname;
        try {
            hostname = InetAddress.getLocalHost().getHostName();
        } catch (Exception ex) {
            hostname = System.getenv("HOSTNAME");
            if (hostname == null || hostname.isBlank()) {
                hostname = "unknown";
            }
        }
        String os = System.getProperty("os.name", "unknown") + " " + System.getProperty("os.version", "");
        String osRelease = null;
        try {
            Path osReleasePath = Path.of("/etc/os-release");
            if (Files.isRegularFile(osReleasePath)) {
                for (String line : Files.readAllLines(osReleasePath)) {
                    if (line.startsWith("PRETTY_NAME=")) {
                        osRelease = line.substring("PRETTY_NAME=".length()).strip();
                        if (osRelease.length() >= 2 && osRelease.startsWith("\"") && osRelease.endsWith("\"")) {
                            osRelease = osRelease.substring(1, osRelease.length() - 1);
                        }
                        break;
                    }
                }
            }
        } catch (Exception ignored) {
            // 使用 os.name + os.version 回退
        }
        if (osRelease != null && !osRelease.isBlank()) {
            os = osRelease;
        }

        String kernel = firstLine(Path.of("/proc/sys/kernel/osrelease"));
        if (kernel == null || kernel.isBlank()) {
            kernel = System.getProperty("os.version", "unknown");
        }

        String cpuModel = readCpuModel();
        int cpuCores = Runtime.getRuntime().availableProcessors();
        List<Double> loadAverage = readLoadAverage();
        long uptimeSeconds = readUptimeSeconds();
        String javaVersion = System.getProperty("java.version", "");
        String version = appVersion == null || appVersion.isBlank() ? "1.0.0" : appVersion;

        return new AdminSystemVO.ServerInfo(hostname, os.strip(), kernel.strip(),
                System.getProperty("os.arch", "unknown"), cpuModel, cpuCores, loadAverage, uptimeSeconds,
                javaVersion, version);
    }

    private String readCpuModel() {
        try {
            Path cpuInfo = Path.of("/proc/cpuinfo");
            if (Files.isRegularFile(cpuInfo)) {
                for (String line : Files.readAllLines(cpuInfo)) {
                    int colon = line.indexOf(':');
                    if (colon > 0 && line.substring(0, colon).trim().equalsIgnoreCase("model name")) {
                        String model = line.substring(colon + 1).trim();
                        if (!model.isEmpty()) {
                            return model;
                        }
                    }
                }
            }
        } catch (Exception ignored) {
            // fallthrough
        }
        String env = System.getenv("PROCESSOR_IDENTIFIER");
        return env == null || env.isBlank() ? "unknown" : env.trim();
    }

    private List<Double> readLoadAverage() {
        try {
            Path path = Path.of("/proc/loadavg");
            if (Files.isRegularFile(path)) {
                String line = firstLine(path);
                if (line != null) {
                    String[] parts = line.trim().split("\\s+");
                    if (parts.length >= 3) {
                        List<Double> loads = new ArrayList<>(3);
                        for (int i = 0; i < 3; i++) {
                            loads.add(Double.parseDouble(parts[i]));
                        }
                        return loads;
                    }
                }
            }
        } catch (Exception ignored) {
            // fallthrough
        }
        // 非 Linux 回退：只有 1 分钟平均（不可用时为 -1）→ 返回 3 个 double
        double fallback = -1;
        try {
            fallback = ManagementFactory.getOperatingSystemMXBean().getSystemLoadAverage();
        } catch (Exception ignored) {
            // 用 0
        }
        double value = fallback >= 0 ? Math.round(fallback * 100.0) / 100.0 : 0.0;
        return List.of(value, value, value);
    }

    private long readUptimeSeconds() {
        try {
            String line = firstLine(Path.of("/proc/uptime"));
            if (line != null) {
                String first = line.trim().split("\\s+")[0];
                return (long) Math.floor(Double.parseDouble(first));
            }
        } catch (Exception ignored) {
            // fallthrough
        }
        return ManagementFactory.getRuntimeMXBean().getUptime() / 1000L;
    }

    private String firstLine(Path path) {
        try {
            if (Files.isRegularFile(path)) {
                List<String> lines = Files.readAllLines(path);
                return lines.isEmpty() ? null : lines.get(0);
            }
        } catch (Exception ignored) {
            // 由调用方回退
        }
        return null;
    }

    // ------------------------------------------------------------------ memory

    private AdminSystemVO.MemoryInfo readMemory() {
        Long totalKb = null;
        Long availableKb = null;
        Long swapTotalKb = null;
        Long swapFreeKb = null;
        try {
            Path meminfo = Path.of("/proc/meminfo");
            if (Files.isRegularFile(meminfo)) {
                Map<String, Long> values = new HashMap<>();
                for (String line : Files.readAllLines(meminfo)) {
                    int colon = line.indexOf(':');
                    if (colon <= 0) {
                        continue;
                    }
                    String key = line.substring(0, colon).trim();
                    String[] parts = line.substring(colon + 1).trim().split("\\s+");
                    if (parts.length > 0) {
                        try {
                            values.put(key, Long.parseLong(parts[0]));
                        } catch (NumberFormatException ignored) {
                            // skip malformed
                        }
                    }
                }
                totalKb = values.get("MemTotal");
                availableKb = values.get("MemAvailable");
                if (availableKb == null && values.containsKey("MemFree")) {
                    availableKb = values.getOrDefault("MemFree", 0L)
                            + values.getOrDefault("Buffers", 0L)
                            + values.getOrDefault("Cached", 0L);
                }
                swapTotalKb = values.getOrDefault("SwapTotal", 0L);
                swapFreeKb = values.getOrDefault("SwapFree", 0L);
            }
        } catch (Exception ignored) {
            // fallthrough to MXBean
        }
        if (totalKb != null && totalKb > 0) {
            long total = totalKb * 1024L;
            long available = Math.max(0L, (availableKb == null ? 0L : availableKb) * 1024L);
            available = Math.min(available, total);
            long used = Math.max(0L, total - available);
            long swapTotal = Math.max(0L, (swapTotalKb == null ? 0L : swapTotalKb) * 1024L);
            long swapFree = Math.max(0L, (swapFreeKb == null ? 0L : swapFreeKb) * 1024L);
            long swapUsed = Math.max(0L, swapTotal - Math.min(swapTotal, swapFree));
            return new AdminSystemVO.MemoryInfo(total, used, available, percent(used, total),
                    swapTotal, swapUsed, percent(swapUsed, swapTotal));
        }
        // 非 Linux 回退（Windows 本地开发等）
        try {
            java.lang.management.OperatingSystemMXBean base = ManagementFactory.getOperatingSystemMXBean();
            if (base instanceof com.sun.management.OperatingSystemMXBean osBean) {
                long total = Math.max(0L, osBean.getTotalMemorySize());
                long free = Math.max(0L, osBean.getFreeMemorySize());
                long available = Math.min(free, total);
                long used = Math.max(0L, total - available);
                long swapTotal = Math.max(0L, osBean.getTotalSwapSpaceSize());
                long swapFree = Math.max(0L, osBean.getFreeSwapSpaceSize());
                long swapUsed = Math.max(0L, swapTotal - Math.min(swapTotal, swapFree));
                return new AdminSystemVO.MemoryInfo(total, used, available, percent(used, total),
                        swapTotal, swapUsed, percent(swapUsed, swapTotal));
            }
        } catch (Throwable ignored) {
            // 返回零值
        }
        return new AdminSystemVO.MemoryInfo(0L, 0L, 0L, 0.0, 0L, 0L, 0.0);
    }

    // ------------------------------------------------------------------ storage

    private AdminSystemVO.StorageInfo readStorage() {
        Path uploadDir = Path.of(appProperties.upload().dir()).toAbsolutePath().normalize();
        long total = 0L;
        long usable = 0L;
        try {
            FileStore store = Files.getFileStore(uploadDir);
            total = store.getTotalSpace();
            usable = store.getUsableSpace();
        } catch (Exception ex) {
            try {
                total = uploadDir.toFile().getTotalSpace();
                usable = uploadDir.toFile().getUsableSpace();
            } catch (Exception ignored) {
                // 保持 0
            }
            log.debug("读取文件系统容量失败，已回退 File API dir={}: {}", uploadDir, ex.toString());
        }
        total = Math.max(0L, total);
        usable = Math.max(0L, Math.min(usable, total));
        long used = Math.max(0L, total - usable);
        UploadsUsage usage = readUploadsUsage(uploadDir);
        return new AdminSystemVO.StorageInfo(total, used, usable, percent(used, total),
                usage.bytes(), usage.files());
    }

    /** 遍历 uploads 目录统计文件数与总字节数；缓存 30 秒（避免每次请求遍历大目录）。 */
    private UploadsUsage readUploadsUsage(Path uploadDir) {
        long now = System.currentTimeMillis();
        UploadsUsage cached = uploadsUsageCache;
        if (cached != null && now - cached.computedAt() < UPLOADS_CACHE_TTL_MS) {
            return cached;
        }
        synchronized (this) {
            cached = uploadsUsageCache;
            if (cached != null && now - cached.computedAt() < UPLOADS_CACHE_TTL_MS) {
                return cached;
            }
            long bytes = 0L;
            long files = 0L;
            if (Files.isDirectory(uploadDir)) {
                try (Stream<Path> walk = Files.walk(uploadDir)) {
                    for (Path path : (Iterable<Path>) walk::iterator) {
                        if (Files.isRegularFile(path)) {
                            files++;
                            try {
                                bytes += Files.size(path);
                            } catch (IOException ignored) {
                                // 文件可能在遍历时被删除
                            }
                        }
                    }
                } catch (Exception ex) {
                    log.warn("统计 uploads 目录失败 dir={}: {}", uploadDir, ex.toString());
                }
            }
            UploadsUsage fresh = new UploadsUsage(bytes, files, now);
            uploadsUsageCache = fresh;
            return fresh;
        }
    }

    // ------------------------------------------------------------------ traffic

    private AdminSystemVO.TrafficInfo readTraffic() {
        String stateFile = appProperties.monitor().trafficStateFile();
        if (stateFile == null || stateFile.isBlank()) {
            return unavailableTraffic("未配置流量状态文件，流量数据暂不可用");
        }
        Path path;
        try {
            path = Path.of(stateFile);
        } catch (Exception ex) {
            return unavailableTraffic("流量数据暂不可用");
        }
        if (!Files.isRegularFile(path)) {
            return unavailableTraffic("暂无流量数据（采集脚本尚未生成 traffic.json）");
        }
        try {
            JsonNode root = objectMapper.readTree(path.toFile());
            if (root == null || !root.isObject() || !root.hasNonNull("usedBytes")) {
                return unavailableTraffic("流量数据格式无效，暂不可用");
            }
            long used = Math.max(0L, longValue(root, "usedBytes", 0L));
            long quota = Math.max(0L, longValue(root, "quotaBytes", 0L));
            Long remainingNode = longValueOrNull(root, "remainingBytes");
            long remaining = Math.max(0L, remainingNode != null ? remainingNode : Math.max(0L, quota - used));
            double usedPercent;
            if (root.hasNonNull("usedPercent") && root.get("usedPercent").isNumber()) {
                usedPercent = root.get("usedPercent").asDouble();
            } else {
                usedPercent = quota > 0 ? Math.min(100.0, round1(used * 100.0 / quota)) : 0.0;
            }
            String cycleStart = textValue(root, "cycleStart");
            String cycleEnd = textValue(root, "cycleEnd");
            String measuredAt = textValue(root, "measuredAt");
            String source = textValue(root, "source");
            String note = textValue(root, "note");
            if (source == null) {
                source = "local-net-counter";
            }
            if (note == null) {
                note = "本地网卡计数统计，仅供参考；实际以华为云控制台为准";
            }
            return new AdminSystemVO.TrafficInfo(true, used, quota, remaining, usedPercent,
                    cycleStart, cycleEnd, measuredAt, source, note);
        } catch (Exception ex) {
            log.warn("读取流量状态文件失败 path={}: {}", path, ex.toString());
            return unavailableTraffic("流量状态文件读取失败，暂不可用");
        }
    }

    private AdminSystemVO.TrafficInfo unavailableTraffic(String note) {
        return new AdminSystemVO.TrafficInfo(false, 0L, 0L, 0L, 0.0, null, null, null, null, note);
    }

    private long longValue(JsonNode root, String field, long fallback) {
        Long value = longValueOrNull(root, field);
        return value == null ? fallback : value;
    }

    private Long longValueOrNull(JsonNode root, String field) {
        JsonNode node = root.get(field);
        if (node == null || node.isNull()) {
            return null;
        }
        if (node.isNumber()) {
            return node.asLong();
        }
        if (node.isTextual()) {
            try {
                return Long.parseLong(node.asText().trim());
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    private String textValue(JsonNode root, String field) {
        JsonNode node = root.get(field);
        if (node == null || node.isNull()) {
            return null;
        }
        String value = node.asText("").strip();
        return value.isEmpty() ? null : value;
    }

    // ------------------------------------------------------------------ helpers

    private static double percent(long used, long total) {
        if (total <= 0) {
            return 0.0;
        }
        return round1(Math.min(100.0, used * 100.0 / total));
    }

    private static double round1(double value) {
        return Math.round(value * 10.0) / 10.0;
    }
}
