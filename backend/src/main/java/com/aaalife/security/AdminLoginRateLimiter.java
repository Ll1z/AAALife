package com.aaalife.security;

import com.aaalife.config.AppProperties;
import org.springframework.stereotype.Component;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 管理员登录内存限流（docs/13 §1.3；单实例、线程安全、服务重启后清零）。
 *
 * <p>两层限流（同一窗口/锁定时长）：
 * <ul>
 *   <li>单键：{@code 账号键 + "|" + 可信 clientIp}，默认 5 次失败 → 锁定 15 分钟（主要防线）；</li>
 *   <li>账号级（跨 IP）：{@code 账号键}，默认 20 次失败 → 锁定该账号 15 分钟（缓解分布式 IP 轮换）。</li>
 * </ul>
 * 账号键由调用方在**解析出真实账号后**构造：存在用户（任意角色）→ {@code uid:<userId>}；
 * 不存在 → {@code input:<trim+lower+NFKC>}。因此大小写/重音/全角等价写法共享同一计数，不能绕过。
 * 第 1..N 次失败仍返回 40120（第 N 次触发锁定），锁定后的下一次尝试返回 42920（即使密码正确）；
 * 成功登录同时清零单键与账号级计数；锁定期满后失败计数清零。</p>
 *
 * <p>内存上限：最多保留 {@value #MAX_ENTRIES} 个键（每 {@value #CLEANUP_INTERVAL_OPS} 次失败或超过上限时清理过期条目；
 * 极端情况下仍超上限则整体清空，避免 map 无限增长）。</p>
 */
@Component
public class AdminLoginRateLimiter {

    private static final int MAX_ENTRIES = 10_000;
    private static final int CLEANUP_INTERVAL_OPS = 256;

    private final int maxAttempts;
    private final int globalMaxAttempts;
    private final long windowMillis;
    private final long lockMillis;
    private final ConcurrentHashMap<String, Attempt> attempts = new ConcurrentHashMap<>();
    private final AtomicLong operations = new AtomicLong();

    public AdminLoginRateLimiter(AppProperties appProperties) {
        AppProperties.AdminLogin cfg = appProperties.adminLogin();
        int configuredMax = cfg == null ? 5 : cfg.maxAttempts();
        int configuredGlobalMax = cfg == null ? 20 : cfg.globalMaxAttempts();
        long configuredWindow = cfg == null ? 900 : cfg.windowSeconds();
        long configuredLock = cfg == null ? 900 : cfg.lockSeconds();
        this.maxAttempts = configuredMax > 0 ? configuredMax : 5;
        this.globalMaxAttempts = configuredGlobalMax > 0 ? configuredGlobalMax : 20;
        this.windowMillis = Math.max(1L, configuredWindow) * 1000L;
        this.lockMillis = Math.max(1L, configuredLock) * 1000L;
    }

    public int maxAttempts() {
        return maxAttempts;
    }

    public int globalMaxAttempts() {
        return globalMaxAttempts;
    }

    /** 单键：账号键 + 可信客户端 IP。 */
    public static String perIpKey(String accountKey, String clientIp) {
        return accountKey + "|" + (clientIp == null ? "" : clientIp);
    }

    /**
     * 查询锁定状态：返回剩余秒数（向上取整，≥1）；未锁定返回 0。
     * 若锁已到期，则清理该键失败记录（窗口重新开始）。
     */
    public int retryAfterSeconds(String key) {
        Attempt attempt = attempts.get(key);
        if (attempt == null) {
            return 0;
        }
        long now = System.currentTimeMillis();
        synchronized (attempt) {
            if (attempt.lockedUntilMillis > now) {
                long remainMillis = attempt.lockedUntilMillis - now;
                return (int) Math.max(1L, (remainMillis + 999L) / 1000L);
            }
            if (attempt.lockedUntilMillis != 0L) {
                // 锁已到期：清零后重新计数（新窗口）
                attempt.reset();
            }
            if (attempt.failures.isEmpty() && attempt.lockedUntilMillis == 0L) {
                attempts.remove(key, attempt);
            }
            return 0;
        }
    }

    /**
     * 记录一次凭据失败；达到该键阈值时设置锁定（本次失败仍按 40120 返回，下一次尝试开始 42920）。
     *
     * @param key   单键（账号键|IP）或账号级键
     * @param limit 该键的失败次数阈值（单键 ADMIN_LOGIN_MAX_ATTEMPTS；账号级 ADMIN_LOGIN_GLOBAL_MAX_ATTEMPTS）
     */
    public void recordFailure(String key, int limit) {
        int threshold = limit > 0 ? limit : maxAttempts;
        long now = System.currentTimeMillis();
        Attempt attempt = attempts.computeIfAbsent(key, ignored -> new Attempt());
        synchronized (attempt) {
            if (attempt.lockedUntilMillis > now) {
                return;
            }
            if (attempt.lockedUntilMillis != 0L) {
                attempt.reset();
            }
            attempt.failures.addLast(now);
            while (!attempt.failures.isEmpty() && (now - attempt.failures.peekFirst()) >= windowMillis) {
                attempt.failures.pollFirst();
            }
            if (attempt.failures.size() >= threshold) {
                attempt.lockedUntilMillis = now + lockMillis;
                attempt.failures.clear();
            }
        }
        long op = operations.incrementAndGet();
        if (op % CLEANUP_INTERVAL_OPS == 0L || attempts.size() > MAX_ENTRIES) {
            cleanup(now);
        }
    }

    /** 成功登录后清除该键的失败计数与锁定（其它键不受影响）。 */
    public void reset(String key) {
        attempts.remove(key);
    }

    private void cleanup(long now) {
        for (Map.Entry<String, Attempt> entry : attempts.entrySet()) {
            Attempt attempt = entry.getValue();
            synchronized (attempt) {
                boolean locked = attempt.lockedUntilMillis > now;
                boolean recentFailure = !attempt.failures.isEmpty()
                        && (now - attempt.failures.peekLast()) < windowMillis;
                if (!locked && !recentFailure) {
                    attempts.remove(entry.getKey(), attempt);
                }
            }
        }
        if (attempts.size() > MAX_ENTRIES) {
            // 硬上限兜底：极端情况下避免内存无限增长（会重置当前限流状态）
            attempts.clear();
        }
    }

    private static final class Attempt {
        private final Deque<Long> failures = new ArrayDeque<>();
        private long lockedUntilMillis;

        private void reset() {
            failures.clear();
            lockedUntilMillis = 0L;
        }
    }
}
