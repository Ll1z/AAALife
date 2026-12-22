package com.aaalife.service;

import com.aaalife.dto.admin.AdminSystemVO;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 第 4 期逻辑单测：存储/流量告警阈值、顺序、文案，以及告警 cooldown（同 key 同 level / 切换 / 恢复）。
 */
class SystemAlertRulesTest {

    private static final AdminSystemVO.Thresholds THRESHOLDS =
            new AdminSystemVO.Thresholds(80, 90, 80, 90);

    @Test
    void belowWarn_noAlerts() {
        List<AdminSystemVO.Alert> alerts = SystemAlertRules.evaluate(79.9, 1000L, true, 79.9, 500L, THRESHOLDS);
        assertTrue(alerts.isEmpty());
    }

    @Test
    void storage80_warning_storage90_critical() {
        List<AdminSystemVO.Alert> warn = SystemAlertRules.evaluate(80.0, 100L, false, 0.0, null, THRESHOLDS);
        assertEquals(1, warn.size());
        AdminSystemVO.Alert a = warn.get(0);
        assertEquals("storage", a.key());
        assertEquals("WARNING", a.level());
        assertEquals("存储空间不足", a.title());
        assertEquals(80.0, a.percent());
        assertEquals(80.0, a.thresholdPercent());
        assertEquals(100L, a.remainingBytes());
        assertTrue(a.message().contains("80.0%"));
        assertTrue(a.message().contains("80%"));

        AdminSystemVO.Alert critical = SystemAlertRules.evaluate(90.0, 100L, false, 0.0, null, THRESHOLDS)
                .get(0);
        assertEquals("CRITICAL", critical.level());
        assertEquals("存储空间严重不足", critical.title());
        assertEquals(90.0, critical.thresholdPercent());
        assertEquals(90, critical.percent());
    }

    @Test
    void traffic_isEvaluatedOnlyWhenAvailable_andOrderIsStorageThenTraffic() {
        List<AdminSystemVO.Alert> both = SystemAlertRules.evaluate(85.0, 1000L, true, 92.0, 500L, THRESHOLDS);
        assertEquals(2, both.size());
        assertEquals("storage", both.get(0).key());
        assertEquals("WARNING", both.get(0).level());
        assertEquals("traffic", both.get(1).key());
        assertEquals("CRITICAL", both.get(1).level());
        assertEquals("流量使用即将超限", both.get(1).title());
        assertEquals(92.0, both.get(1).percent());
        assertEquals(90.0, both.get(1).thresholdPercent());
        assertEquals(500L, both.get(1).remainingBytes());

        List<AdminSystemVO.Alert> unavailable = SystemAlertRules.evaluate(85.0, 1000L, false, 99.0, 0L, THRESHOLDS);
        assertEquals(1, unavailable.size());
        assertEquals("storage", unavailable.get(0).key());

        List<AdminSystemVO.Alert> trafficOnly = SystemAlertRules.evaluate(10.0, 1000L, true, 85.0, 900L, THRESHOLDS);
        assertEquals(1, trafficOnly.size());
        assertEquals("traffic", trafficOnly.get(0).key());
        assertEquals("WARNING", trafficOnly.get(0).level());
        assertEquals("流量使用接近上限", trafficOnly.get(0).title());
    }

    @Test
    void exactThresholdBoundariesInclusive() {
        assertEquals("WARNING", SystemAlertRules.evaluate(80.0, 0, false, 0, null, THRESHOLDS).get(0).level());
        assertEquals("CRITICAL", SystemAlertRules.evaluate(90.0, 0, false, 0, null, THRESHOLDS).get(0).level());
        assertTrue(SystemAlertRules.evaluate(89.99, 0, false, 0, null, THRESHOLDS).get(0).level().equals("WARNING"));
        assertTrue(SystemAlertRules.evaluate(79.99, 0, false, 0, null, THRESHOLDS).isEmpty());
    }

    @Test
    void customThresholdsAreHonored() {
        AdminSystemVO.Thresholds custom = new AdminSystemVO.Thresholds(70, 95, 60, 85);
        assertEquals("WARNING", SystemAlertRules.evaluate(75.0, 0, false, 0, null, custom).get(0).level());
        assertEquals("CRITICAL", SystemAlertRules.evaluate(95.0, 0, false, 0, null, custom).get(0).level());
        List<AdminSystemVO.Alert> traffic = SystemAlertRules.evaluate(0.0, 0, true, 85.0, 1L, custom);
        assertEquals("CRITICAL", traffic.get(0).level());
        assertEquals(85.0, traffic.get(0).thresholdPercent());
    }

    @Test
    void alertSubjectAndBody_containRequiredFields() {
        AdminSystemVO.Alert alert = new AdminSystemVO.Alert("storage", "WARNING", "存储空间不足",
                "存储空间已使用 82.0%（阈值 80%），剩余 10.00 GiB。请及时清理无用素材或扩容磁盘。",
                82.0, 80.0, 10L * 1024 * 1024 * 1024);
        assertEquals("[半亩告警] 存储空间不足（WARNING）", SystemAlertRules.alertSubject(alert));
        String text = SystemAlertRules.buildAlertText(alert, LocalDateTime.of(2026, 12, 22, 16, 40, 0));
        assertTrue(text.contains("当前使用率：82.0%"));
        assertTrue(text.contains("告警阈值：80%"));
        assertTrue(text.contains("剩余：10.00 GiB"));
        assertTrue(text.contains("检测时间：2026-12-22 16:40:00"));
        assertTrue(text.contains("建议："));
        assertTrue(text.contains("半亩"));
        assertTrue(text.contains("存储空间不足"));
        // 流量告警正文带“以华为云控制台为准”的提示
        AdminSystemVO.Alert traffic = SystemAlertRules.evaluate(0, 0, true, 91, 1234L, THRESHOLDS).get(0);
        String trafficText = SystemAlertRules.buildAlertText(traffic, LocalDateTime.of(2026, 12, 22, 16, 40, 0));
        assertTrue(trafficText.contains("华为云控制台"));
        assertTrue(trafficText.contains("当前使用率：91.0%"));
        assertTrue(trafficText.contains("告警阈值：90%"));
        assertTrue(trafficText.contains("剩余：1.21 KiB"));
    }

    @Test
    void formatBytes_andPercent() {
        assertEquals("0 B", SystemAlertRules.formatBytes(0L));
        assertEquals("512 B", SystemAlertRules.formatBytes(512L));
        assertEquals("1.00 KiB", SystemAlertRules.formatBytes(1024L));
        assertEquals("1.50 MiB", SystemAlertRules.formatBytes(1024L * 1024L * 3 / 2));
        assertEquals("2.00 GiB", SystemAlertRules.formatBytes(2L * 1024 * 1024 * 1024));
        assertEquals("未知", SystemAlertRules.formatBytes(null));
        assertEquals("82.0%", SystemAlertRules.formatPercent(82.0));
        assertEquals("80%", SystemAlertRules.formatThreshold(80.0));
        assertEquals("85.5%", SystemAlertRules.formatThreshold(85.5));
    }

    // ------------------------------------------------------------------ cooldown

    @Test
    void cooldown_sameKeySameLevel_suppressedUntilCooldownElapsed() {
        AlertCooldown cooldown = new AlertCooldown();
        Instant t0 = Instant.parse("2026-12-22T08:00:00Z");
        assertTrue(cooldown.shouldSend("storage", "WARNING", t0, 360));
        cooldown.markSent("storage", "WARNING", t0);
        assertFalse(cooldown.shouldSend("storage", "WARNING", t0.plusSeconds(60), 360));
        assertFalse(cooldown.shouldSend("storage", "WARNING", t0.plusSeconds(359 * 60), 360));
        assertTrue(cooldown.shouldSend("storage", "WARNING", t0.plusSeconds(360 * 60), 360));
        // 其它 key 独立，不受影响
        assertTrue(cooldown.shouldSend("traffic", "WARNING", t0.plusSeconds(60), 360));
    }

    @Test
    void cooldown_levelSwitchImmediately_alsoSwitchBack() {
        AlertCooldown cooldown = new AlertCooldown();
        Instant t0 = Instant.parse("2026-12-22T08:00:00Z");
        cooldown.markSent("storage", "WARNING", t0);
        assertTrue(cooldown.shouldSend("storage", "CRITICAL", t0.plusSeconds(60), 360),
                "WARNING→CRITICAL 应立即发送");
        cooldown.markSent("storage", "CRITICAL", t0.plusSeconds(60));
        assertFalse(cooldown.shouldSend("storage", "CRITICAL", t0.plusSeconds(120), 360));
        assertTrue(cooldown.shouldSend("storage", "WARNING", t0.plusSeconds(180), 360),
                "CRITICAL→WARNING 切换应立即发送（即使旧 WARNING 还在 360 分钟内）");
    }

    @Test
    void cooldown_recoveryClearsState_nextAlertSentImmediately() {
        AlertCooldown cooldown = new AlertCooldown();
        Instant t0 = Instant.parse("2026-12-22T08:00:00Z");
        cooldown.markSent("storage", "WARNING", t0);
        cooldown.retainKeys(Set.of("storage"));
        assertEquals(1, cooldown.size());
        assertFalse(cooldown.shouldSend("storage", "WARNING", t0.plusSeconds(60), 360));
        // 告警恢复（当前无 alert）→ 清空状态
        cooldown.retainKeys(Set.of());
        assertEquals(0, cooldown.size());
        assertTrue(cooldown.shouldSend("storage", "WARNING", t0.plusSeconds(120), 360));
    }

    @Test
    void cooldown_zeroMinutes_allowsEveryCycle_failureNotRecordedRetries() {
        AlertCooldown cooldown = new AlertCooldown();
        Instant t0 = Instant.parse("2026-12-22T08:00:00Z");
        cooldown.markSent("traffic", "CRITICAL", t0);
        assertTrue(cooldown.shouldSend("traffic", "CRITICAL", t0, 0));
        // 发送失败不 markSent → 下轮仍应发送：用新 key 模拟“从未成功发送”
        AlertCooldown fresh = new AlertCooldown();
        assertTrue(fresh.shouldSend("traffic", "CRITICAL", t0, 360));
        assertTrue(fresh.shouldSend("traffic", "CRITICAL", t0.plusSeconds(300), 360));
        fresh.markSent("traffic", "CRITICAL", t0.plusSeconds(300));
        assertFalse(fresh.shouldSend("traffic", "CRITICAL", t0.plusSeconds(600), 360));
    }
}
