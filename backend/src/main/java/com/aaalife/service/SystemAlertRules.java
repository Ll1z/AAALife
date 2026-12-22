package com.aaalife.service;

import com.aaalife.common.TimeUtils;
import com.aaalife.dto.admin.AdminSystemVO;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 第 4 期存储/流量告警规则（纯函数，便于单测）：
 * - storage：usedPercent ≥ storageWarn → WARNING；≥ storageCritical → CRITICAL；
 * - traffic：仅 available 时判定，规则同上（trafficWarn / trafficCritical）；
 * - alerts 顺序固定 storage → traffic；无告警返回空列表；
 * - 告警邮件主题/正文（含当前百分比、阈值、剩余、检测时间、建议）。
 */
public final class SystemAlertRules {

    public static final String KEY_STORAGE = "storage";
    public static final String KEY_TRAFFIC = "traffic";
    public static final String LEVEL_WARNING = "WARNING";
    public static final String LEVEL_CRITICAL = "CRITICAL";
    public static final String BRAND_ALERT_PREFIX = "[半亩告警] ";

    private SystemAlertRules() {
    }

    public static List<AdminSystemVO.Alert> evaluate(double storagePercent, long storageRemainingBytes,
                                                     boolean trafficAvailable, double trafficPercent,
                                                     Long trafficRemainingBytes,
                                                     AdminSystemVO.Thresholds thresholds) {
        List<AdminSystemVO.Alert> alerts = new ArrayList<>();
        String storageLevel = level(storagePercent, thresholds.storageWarnPercent(),
                thresholds.storageCriticalPercent());
        if (storageLevel != null) {
            alerts.add(storageAlert(storageLevel, storagePercent,
                    storageLevel.equals(LEVEL_CRITICAL) ? thresholds.storageCriticalPercent()
                            : thresholds.storageWarnPercent(), storageRemainingBytes));
        }
        if (trafficAvailable) {
            String trafficLevel = level(trafficPercent, thresholds.trafficWarnPercent(),
                    thresholds.trafficCriticalPercent());
            if (trafficLevel != null) {
                alerts.add(trafficAlert(trafficLevel, trafficPercent,
                        trafficLevel.equals(LEVEL_CRITICAL) ? thresholds.trafficCriticalPercent()
                                : thresholds.trafficWarnPercent(),
                        trafficRemainingBytes == null ? 0L : Math.max(0L, trafficRemainingBytes)));
            }
        }
        return alerts;
    }

    private static String level(double percent, double warn, double critical) {
        if (percent >= critical) {
            return LEVEL_CRITICAL;
        }
        if (percent >= warn) {
            return LEVEL_WARNING;
        }
        return null;
    }

    private static AdminSystemVO.Alert storageAlert(String level, double percent, double threshold,
                                                    long remainingBytes) {
        boolean critical = LEVEL_CRITICAL.equals(level);
        String title = critical ? "存储空间严重不足" : "存储空间不足";
        String message = "存储空间已使用 " + formatPercent(percent) + "（阈值 " + formatThreshold(threshold)
                + "），剩余 " + formatBytes(remainingBytes) + "。"
                + (critical ? "空间即将耗尽，请立即清理无用素材或扩容磁盘。"
                : "请及时清理无用素材或扩容磁盘。");
        return new AdminSystemVO.Alert(KEY_STORAGE, level, title, message, round1(percent), threshold,
                Math.max(0L, remainingBytes));
    }

    private static AdminSystemVO.Alert trafficAlert(String level, double percent, double threshold,
                                                    long remainingBytes) {
        boolean critical = LEVEL_CRITICAL.equals(level);
        String title = critical ? "流量使用即将超限" : "流量使用接近上限";
        String message = "本月流量已使用 " + formatPercent(percent) + "（阈值 " + formatThreshold(threshold)
                + "），剩余 " + formatBytes(remainingBytes) + "。"
                + "本地网卡计数仅供参考，实际流量与剩余以华为云控制台为准。";
        return new AdminSystemVO.Alert(KEY_TRAFFIC, level, title, message, round1(percent), threshold,
                Math.max(0L, remainingBytes));
    }

    // ------------------------------------------------------------------ 邮件内容

    public static String alertSubject(AdminSystemVO.Alert alert) {
        return BRAND_ALERT_PREFIX + alert.title() + "（" + alert.level() + "）";
    }

    /** 告警邮件正文：当前百分比 / 阈值 / 剩余 / 检测时间 / 建议 均包含。 */
    public static String buildAlertText(AdminSystemVO.Alert alert, LocalDateTime detectedAt) {
        String time = detectedAt == null ? TimeUtils.format(TimeUtils.now()) : TimeUtils.format(detectedAt);
        return "半亩资源告警（" + alert.level() + "）\n\n"
                + "【" + alert.title() + "】\n"
                + alert.message() + "\n\n"
                + "当前使用率：" + formatPercent(alert.percent()) + "\n"
                + "告警阈值：" + formatThreshold(alert.thresholdPercent()) + "\n"
                + "剩余：" + formatBytes(alert.remainingBytes()) + "\n"
                + "检测时间：" + time + "\n"
                + "建议：" + suggestion(alert.key(), alert.level()) + "\n\n"
                + "请登录管理台「服务器资源」页（/admin/system）查看详情；告警恢复后不会再重复发送。\n"
                + "—— 半亩 · 试运行中\n";
    }

    public static String suggestion(String key, String level) {
        if (KEY_STORAGE.equals(key)) {
            return LEVEL_CRITICAL.equals(level)
                    ? "请立即清理无用素材或扩容磁盘，避免上传/处理失败。"
                    : "请及时清理无用素材或扩容磁盘，并关注后续变化。";
        }
        if (KEY_TRAFFIC.equals(key)) {
            return "请留意流量使用情况，必要时升级套餐或减少大流量下载；实际流量以华为云控制台为准。";
        }
        return "请登录管理台查看服务器资源详情。";
    }

    // ------------------------------------------------------------------ 格式化

    public static String formatPercent(double percent) {
        return String.format(Locale.ROOT, "%.1f%%", percent);
    }

    /** 阈值：整数则不显示小数（80 → "80%"），否则保留 1 位（如 85.5%）。 */
    public static String formatThreshold(double threshold) {
        if (Math.abs(threshold - Math.rint(threshold)) < 1e-9) {
            return String.format(Locale.ROOT, "%.0f%%", threshold);
        }
        return String.format(Locale.ROOT, "%.1f%%", threshold);
    }

    public static String formatBytes(Long bytes) {
        if (bytes == null) {
            return "未知";
        }
        long value = Math.max(0L, bytes);
        if (value < 1024L) {
            return value + " B";
        }
        String[] units = {"KiB", "MiB", "GiB", "TiB", "PiB"};
        double scaled = value;
        int unit = -1;
        while (scaled >= 1024.0 && unit < units.length - 1) {
            scaled /= 1024.0;
            unit++;
        }
        return String.format(Locale.ROOT, "%.2f %s", scaled, units[unit]);
    }

    public static double round1(double value) {
        if (!Double.isFinite(value)) {
            return 0.0;
        }
        return Math.round(value * 10.0) / 10.0;
    }
}
