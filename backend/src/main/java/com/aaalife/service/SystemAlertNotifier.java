package com.aaalife.service;

import com.aaalife.common.TextUtils;
import com.aaalife.config.AppProperties;
import com.aaalife.dto.admin.AdminSystemVO;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 第 4 期定时告警（@Scheduled，默认每 5 分钟；启动后首轮 30s）：
 * - 关闭 SMTP 时只清理冷却状态、不发邮件；
 * - 有告警且 SMTP 开启时，向 ALERT_EMAIL 逐条发送（每条独立冷却判定）；
 * - 同一 key 同一 level 在 ALERT_COOLDOWN_MINUTES（默认 360）内不重复；WARNING↔CRITICAL 切换立即发；
 * - 告警解除后清空该 key 的冷却状态，下次告警立即发；发送失败只 log 且不记 lastSent（下一轮重试）；
 * - 内存记录 lastSent，重启可重发（契约允许）。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SystemAlertNotifier {

    private final AppProperties appProperties;
    private final SystemMonitorService systemMonitorService;
    private final MailSenderService mailSenderService;

    private final AlertCooldown cooldown = new AlertCooldown();

    @Scheduled(initialDelayString = "30000",
            fixedDelayString = "${app.monitor.alert-check-interval-ms:300000}")
    public void checkAndNotify() {
        try {
            AdminSystemVO view = systemMonitorService.getSystem();
            List<AdminSystemVO.Alert> alerts = view.alerts();
            Set<String> activeKeys = new HashSet<>();
            for (AdminSystemVO.Alert alert : alerts) {
                activeKeys.add(alert.key());
            }
            // 已恢复的 key 清空冷却状态（下次告警立即发）
            cooldown.retainKeys(activeKeys);

            if (alerts.isEmpty()) {
                return;
            }
            if (!appProperties.email().smtpEnabled()) {
                log.debug("存在 {} 条资源告警，但 SMTP_ENABLED=false，跳过告警邮件", alerts.size());
                return;
            }
            String alertEmail = TextUtils.trimToNull(appProperties.monitor().alertEmail());
            if (alertEmail == null) {
                log.warn("存在 {} 条资源告警，但未配置 ALERT_EMAIL，跳过告警邮件", alerts.size());
                return;
            }
            long cooldownMinutes = appProperties.monitor().alertCooldownMinutes();
            Instant now = Instant.now();
            for (AdminSystemVO.Alert alert : alerts) {
                if (!cooldown.shouldSend(alert.key(), alert.level(), now, cooldownMinutes)) {
                    log.debug("资源告警仍在冷却期内，跳过发送 key={} level={} cooldownMinutes={}",
                            alert.key(), alert.level(), cooldownMinutes);
                    continue;
                }
                boolean sent = mailSenderService.sendAlertEmail(alertEmail, alert, view.generatedAt());
                if (sent) {
                    cooldown.markSent(alert.key(), alert.level(), now);
                    log.info("资源告警邮件已发送并记录冷却 key={} level={} percent={} cooldownMinutes={}",
                            alert.key(), alert.level(), alert.percent(), cooldownMinutes);
                } else {
                    log.warn("资源告警邮件发送失败，不记录冷却（下轮重试） key={} level={}",
                            alert.key(), alert.level());
                }
            }
        } catch (Exception ex) {
            log.warn("资源告警定时检查失败（不影响服务）: {}", ex.toString());
        }
    }
}
