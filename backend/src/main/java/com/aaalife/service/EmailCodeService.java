package com.aaalife.service;

import com.aaalife.common.BusinessException;
import com.aaalife.common.ErrorCode;
import com.aaalife.common.TimeUtils;
import com.aaalife.config.AppProperties;
import com.aaalife.domain.EmailPurpose;
import com.aaalife.domain.EmailVerificationCode;
import com.aaalife.mapper.EmailVerificationCodeMapper;
import com.aaalife.security.PasswordService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.security.SecureRandom;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Locale;

/**
 * 邮箱验证码：6 位 SecureRandom、仅存 BCrypt 哈希、10 分钟有效、60 秒冷却、5 次失败作废、
 * 一次性使用、重发立即作废旧码。
 *
 * <p>事务边界很重要：
 * - issue() 用独立事务，先锁最新记录再检查冷却/作废旧码/写入新码，避免重发把刚发的新码作废；
 * - verifyAndConsume() 用 REQUIRES_NEW + noRollbackFor=BusinessException，保证错误尝试次数
 *   在抛出 40010 后仍能提交（否则失败尝试会被外层事务回滚，5 次上限形同虚设）；
 *   校验通过时把 used_at 立即提交，保证真正一次性。</p>
 */
@Service
@RequiredArgsConstructor
public class EmailCodeService {

    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private final EmailVerificationCodeMapper codeMapper;
    private final PasswordService passwordService;
    private final AppProperties appProperties;

    public record IssuedCode(Long id, String code, long expiresInSeconds, long cooldownSeconds) {
    }

    /**
     * 生成并持久化新验证码（并不负责发送）。同一邮箱同一用途在冷却期内抛出 42900（data.retryAfterSeconds）。
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public IssuedCode issue(String email, EmailPurpose purpose) {
        LocalDateTime now = TimeUtils.now();
        EmailVerificationCode latest = codeMapper.selectLatestForUpdate(email, purpose.name());
        long cooldownSeconds = appProperties.email().codeCooldownSeconds();
        if (latest != null && cooldownSeconds > 0 && latest.getCreatedAt() != null) {
            LocalDateTime unlockAt = latest.getCreatedAt().plusSeconds(cooldownSeconds);
            LocalDateTime nowPrecise = TimeUtils.nowPrecise();
            if (nowPrecise.isBefore(unlockAt)) {
                long remainMillis = Duration.between(nowPrecise, unlockAt).toMillis();
                int retryAfterSeconds = (int) Math.max(1, (remainMillis + 999) / 1000);
                throw BusinessException.tooFrequent(retryAfterSeconds);
            }
        }

        // 重发作废旧码：同一邮箱同一用途所有未使用记录立即 used_at=now
        codeMapper.invalidateUnused(email, purpose.name(), now);

        String rawCode = String.format(Locale.ROOT, "%06d", SECURE_RANDOM.nextInt(1_000_000));
        long ttlSeconds = Math.max(1, appProperties.email().codeTtlSeconds());

        EmailVerificationCode entity = new EmailVerificationCode();
        entity.setEmail(email);
        entity.setPurpose(purpose);
        entity.setCodeHash(passwordService.hash(rawCode));
        entity.setExpiresAt(now.plusSeconds(ttlSeconds));
        entity.setAttempts(0);
        entity.setUsedAt(null);
        entity.setCreatedAt(now);
        codeMapper.insert(entity);

        return new IssuedCode(entity.getId(), rawCode, ttlSeconds, Math.max(0, cooldownSeconds));
    }

    /**
     * 校验并消费验证码；任何失败统一抛 40010（不区分不存在/已用/过期/错误，避免泄露细节）。
     * 失败时 attempts+1，达到上限立即作废；校验通过时立即置 used_at。
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW, noRollbackFor = BusinessException.class)
    public void verifyAndConsume(String email, EmailPurpose purpose, String rawCode) {
        LocalDateTime now = TimeUtils.now();
        EmailVerificationCode latest = codeMapper.selectLatestForUpdate(email, purpose.name());
        if (latest == null) {
            throw codeInvalid();
        }
        if (latest.getUsedAt() != null) {
            throw codeInvalid();
        }
        if (latest.getExpiresAt() == null || !latest.getExpiresAt().isAfter(now)) {
            throw codeInvalid();
        }

        int maxAttempts = Math.max(1, appProperties.email().codeMaxAttempts());
        int attempts = latest.getAttempts() == null ? 0 : latest.getAttempts();
        if (attempts >= maxAttempts) {
            // 兜底：理论上达到上限时已置 used_at；若历史数据未标记，这里补作废
            latest.setUsedAt(now);
            codeMapper.updateById(latest);
            throw codeInvalid();
        }

        boolean matched = rawCode != null && passwordService.matches(rawCode, latest.getCodeHash());
        if (!matched) {
            attempts += 1;
            latest.setAttempts(attempts);
            if (attempts >= maxAttempts) {
                latest.setUsedAt(now);
            }
            codeMapper.updateById(latest);
            throw codeInvalid();
        }

        int used = codeMapper.markUsedById(latest.getId(), now);
        if (used != 1) {
            throw codeInvalid();
        }
    }

    /** SMTP 发送失败时作废刚生成的验证码（独立事务立即提交）。 */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void invalidate(Long codeId) {
        if (codeId != null) {
            codeMapper.markUsedById(codeId, TimeUtils.now());
        }
    }

    private BusinessException codeInvalid() {
        return new BusinessException(ErrorCode.EMAIL_CODE_INVALID, ErrorCode.EMAIL_CODE_INVALID.getDefaultMessage());
    }
}
