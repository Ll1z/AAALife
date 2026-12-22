package com.aaalife.service;

import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 第 4 期告警邮件冷却（内存态，重启可重发，契约允许）：
 * - 同一 key + 同一 level 在 cooldownMinutes 内不重复发送（从上一次成功发送起算）；
 * - level 变化（WARNING ↔ CRITICAL）立即发送；切回原 level 也立即发送（状态按 key 记录当前 level）；
 * - 告警解除（key 不在当前 alerts 中）后清空该 key 状态，下次再告警立即发送；
 * - 发送失败不调用 markSent → 下一轮检查重试。
 */
public class AlertCooldown {

    private record Sent(String level, Instant sentAt) {
    }

    private final Map<String, Sent> sentByKey = new HashMap<>();

    public synchronized boolean shouldSend(String key, String level, Instant now, long cooldownMinutes) {
        Sent sent = sentByKey.get(key);
        if (sent == null) {
            return true;
        }
        if (!Objects.equals(sent.level(), level)) {
            // WARNING ↔ CRITICAL 切换：立即发送
            return true;
        }
        long cooldownMs = Math.max(0L, cooldownMinutes) * 60_000L;
        long elapsedMs = now.toEpochMilli() - sent.sentAt().toEpochMilli();
        return elapsedMs >= cooldownMs;
    }

    public synchronized void markSent(String key, String level, Instant now) {
        sentByKey.put(key, new Sent(level, now));
    }

    /** 只保留仍处于告警的 key；已恢复的 key 清空，便于下次告警立即发送。 */
    public synchronized void retainKeys(Set<String> activeKeys) {
        sentByKey.keySet().retainAll(activeKeys);
    }

    public synchronized void reset() {
        sentByKey.clear();
    }

    public synchronized int size() {
        return sentByKey.size();
    }
}
