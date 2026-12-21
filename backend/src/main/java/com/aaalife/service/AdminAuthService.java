package com.aaalife.service;

import com.aaalife.common.BusinessException;
import com.aaalife.common.ErrorCode;
import com.aaalife.common.TimeUtils;
import com.aaalife.domain.Role;
import com.aaalife.domain.User;
import com.aaalife.domain.UserRefreshToken;
import com.aaalife.dto.admin.AdminAuthSession;
import com.aaalife.dto.admin.AdminLoginRequest;
import com.aaalife.dto.admin.AdminProfileVO;
import com.aaalife.mapper.UserMapper;
import com.aaalife.mapper.UserRefreshTokenMapper;
import com.aaalife.security.AdminLoginRateLimiter;
import com.aaalife.security.GeneratedTokens;
import com.aaalife.security.JwtService;
import com.aaalife.security.JwtValidationException;
import com.aaalife.security.LoginUser;
import com.aaalife.security.ParsedToken;
import com.aaalife.security.PasswordService;
import com.aaalife.security.TokenHasher;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.text.Normalizer;
import java.time.LocalDateTime;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * 第 3 期管理员独立认证（docs/13 §1–§2）：登录、Refresh 轮换、幂等退出、当前管理员资料。
 *
 * <p>与普通用户认证完全隔离：只接受 ADMIN 账号；使用独立 admin_access_token / admin_refresh_token Cookie；
 * Refresh 仍复用 user_refresh_token 表（仅存 SHA-256 摘要）。普通用户 refresh 不接受 ADMIN（AuthService 保持不变）。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AdminAuthService {

    private final UserMapper userMapper;
    private final UserRefreshTokenMapper refreshTokenMapper;
    private final JwtService jwtService;
    private final PasswordService passwordService;
    private final UserAssembler userAssembler;
    private final AdminLoginRateLimiter rateLimiter;

    /** 不存在/非 ADMIN 的账号也做一次 BCrypt 校验，降低用户名/角色枚举的时序差异。 */
    private String dummyPasswordHash;

    @PostConstruct
    void initDummyHash() {
        this.dummyPasswordHash = passwordService.hash(UUID.randomUUID().toString());
    }

    // ------------------------------------------------------------------ 登录（内存限流）

    /**
     * 管理员登录（docs/13 §1.3、§2.1）：
     * 规范化用户名查用户 → **先解析真实账号再构造限流键**（存在用户 uid:&lt;id&gt;；不存在 input:&lt;norm&gt;）→
     * 检查「账号键|可信 clientIp」与「账号级（跨 IP）」两层锁定 → 必须存在且 role=ADMIN → BCrypt →
     * 失败同时累计两层计数（第 N 次触发锁定）→ 成功同时清零两层 → 签发会话。
     * 用户名不存在/非 ADMIN/密码错误统一 40120；锁定期间即使密码正确也 42920（data.retryAfterSeconds + Retry-After）。
     * 大小写/重音/全角等 DB ai_ci 等价写法会解析为同一 uid，共享同一组计数，无法绕过限流。
     */
    @Transactional
    public AdminAuthSession login(AdminLoginRequest request, String clientIp) {
        String normalizedUsername = normalizeUsername(request.getUsername());
        // 先解析真实账号（DB 列 utf8mb4_0900_ai_ci：大小写/重音/宽度不敏感），再以其真实身份构造限流键。
        // 存在用户（无论 ADMIN 还是普通 USER，后者尝试管理员入口同样会累计）→ uid:<userId>；
        // 真正不存在的用户名 → input:<规范化输入>。这样 ádmin/àdmin/ａｄｍｉｎ 与 admin 共享 uid:1。
        User admin = userMapper.selectByUsername(normalizedUsername);
        String accountKey = admin != null ? "uid:" + admin.getId() : "input:" + normalizedUsername;
        String ipKey = AdminLoginRateLimiter.perIpKey(accountKey, clientIp);

        int ipLockedRetry = rateLimiter.retryAfterSeconds(ipKey);
        int accountLockedRetry = rateLimiter.retryAfterSeconds(accountKey);
        int lockedRetryAfter = Math.max(ipLockedRetry, accountLockedRetry);
        if (lockedRetryAfter > 0) {
            log.warn("ADMIN_LOGIN_LOCKED accountKey={} clientIp={} layer={} retryAfterSeconds={}",
                    accountKey, clientIp, accountLockedRetry > 0 ? "account" : "ip", lockedRetryAfter);
            throw loginLocked(lockedRetryAfter);
        }

        boolean credentialsValid = false;
        if (admin != null && admin.getRole() == Role.ADMIN) {
            credentialsValid = passwordService.matches(request.getPassword(), admin.getPasswordHash());
        } else {
            passwordService.matches(request.getPassword(), dummyPasswordHash);
        }

        if (!credentialsValid) {
            // 第 1..N 次失败返回 40120；第 N 次失败记录后开始锁定，第 N+1 次起返回 42920（单键 N=5 / 账号级 N=20）
            rateLimiter.recordFailure(ipKey, rateLimiter.maxAttempts());
            rateLimiter.recordFailure(accountKey, rateLimiter.globalMaxAttempts());
            log.warn("ADMIN_LOGIN_FAILED accountKey={} clientIp={}", accountKey, clientIp);
            throw new BusinessException(ErrorCode.ADMIN_LOGIN_FAILED);
        }

        // 成功登录同时清零「单键」与「账号级」两层失败计数
        rateLimiter.reset(ipKey);
        rateLimiter.reset(accountKey);
        AdminAuthSession session = issueSession(admin);
        log.info("ADMIN_LOGIN_SUCCESS adminId={} username={} clientIp={}", admin.getId(), admin.getUsername(), clientIp);
        return session;
    }

    // ------------------------------------------------------------------ Refresh 轮换

    /**
     * 管理员 Refresh（docs/13 §2.2）：仅接受 role=ADMIN 的 Refresh JWT + DB 有效行；
     * 轮换（旧行撤销 + 新行写入）后签发新 admin Access/Refresh。任何失败统一 40103（Controller 清管理员 Cookie）。
     */
    @Transactional
    public AdminAuthSession refresh(String rawRefreshToken) {
        if (rawRefreshToken == null || rawRefreshToken.isBlank()) {
            throw refreshInvalid();
        }
        ParsedToken parsed;
        try {
            parsed = jwtService.parseRefreshToken(rawRefreshToken);
        } catch (JwtValidationException ex) {
            throw refreshInvalid();
        }
        if (parsed.role() != Role.ADMIN) {
            throw refreshInvalid();
        }

        String tokenHash = TokenHasher.sha256Hex(rawRefreshToken);
        // FOR UPDATE 行锁：并发使用同一个 Refresh 时只有一个请求能轮换成功
        UserRefreshToken row = refreshTokenMapper.selectByHashForUpdate(tokenHash);
        LocalDateTime now = TimeUtils.now();
        if (row == null || row.getRevokedAt() != null
                || row.getExpiresAt() == null || !row.getExpiresAt().isAfter(now)) {
            throw refreshInvalid();
        }
        if (!Objects.equals(row.getUserId(), parsed.userId())) {
            throw refreshInvalid();
        }

        User admin = userMapper.selectById(row.getUserId());
        if (admin == null || admin.getRole() != Role.ADMIN) {
            throw refreshInvalid();
        }

        int revoked = refreshTokenMapper.revokeById(row.getId(), now);
        if (revoked != 1) {
            throw refreshInvalid();
        }
        AdminAuthSession session = issueSession(admin);
        log.info("ADMIN_REFRESH_SUCCESS adminId={}", admin.getId());
        return session;
    }

    // ------------------------------------------------------------------ 退出（公开、幂等）

    /**
     * 管理员退出（docs/13 §2.3）：
     * 若携带有效管理员 Refresh Cookie，或（否则）有效管理员 Access Bearer/Cookie，则撤销该管理员全部 Refresh
     * 并递增 token_version（旧 Access 立即 40102、旧 Refresh 立即 40103）；无效/缺失凭据仍幂等成功（不修改数据）。
     * Controller 在 finally 中总是清除管理员 Cookie。
     */
    @Transactional
    public void logout(String rawRefreshToken, String rawBearerAccessToken, String rawCookieAccessToken) {
        Long adminId = resolveAdminIdFromRefresh(rawRefreshToken);
        if (adminId == null) {
            adminId = resolveAdminIdFromAccess(rawBearerAccessToken);
        }
        if (adminId == null) {
            adminId = resolveAdminIdFromAccess(rawCookieAccessToken);
        }
        if (adminId == null) {
            log.info("ADMIN_LOGOUT_NOOP");
            return;
        }
        User admin = userMapper.selectById(adminId);
        if (admin == null || admin.getRole() != Role.ADMIN) {
            log.info("ADMIN_LOGOUT_NOOP");
            return;
        }
        LocalDateTime now = TimeUtils.now();
        int revoked = refreshTokenMapper.revokeAllByUserId(adminId, now);
        userMapper.incrementTokenVersion(adminId);
        log.info("ADMIN_LOGOUT adminId={} username={} revokedRefreshRows={}", adminId, admin.getUsername(), revoked);
    }

    // ------------------------------------------------------------------ 当前管理员

    public AdminProfileVO me(LoginUser current) {
        User admin = userMapper.selectById(current.id());
        if (admin == null || admin.getRole() != Role.ADMIN) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "无权限访问该接口");
        }
        return userAssembler.toAdminProfileVO(admin);
    }

    // ------------------------------------------------------------------ internals

    private AdminAuthSession issueSession(User admin) {
        int tokenVersion = admin.getTokenVersion() == null ? 0 : admin.getTokenVersion();
        GeneratedTokens tokens = jwtService.generate(admin.getId(), admin.getUsername(), admin.getRole(), tokenVersion);
        UserRefreshToken refreshRow = new UserRefreshToken();
        refreshRow.setUserId(admin.getId());
        refreshRow.setTokenHash(TokenHasher.sha256Hex(tokens.refreshToken()));
        refreshRow.setExpiresAt(tokens.refreshExpiresAt());
        refreshRow.setRevokedAt(null);
        refreshRow.setCreatedAt(tokens.issuedAt());
        refreshTokenMapper.insert(refreshRow);
        return new AdminAuthSession(tokens.accessToken(), tokens.refreshToken(),
                tokens.accessExpiresInSeconds(), userAssembler.toAdminProfileVO(admin));
    }

    /**
     * 从管理员 Refresh Cookie 识别管理员：JWT 有效（type=refresh、role=ADMIN）+ DB 行有效（未撤销/未过期/属于该管理员）。
     * 旧/已撤销 Refresh 不再生效（避免重放旧 Cookie 误伤已重新登录的管理员会话）。
     */
    private Long resolveAdminIdFromRefresh(String rawRefreshToken) {
        if (rawRefreshToken == null || rawRefreshToken.isBlank()) {
            return null;
        }
        ParsedToken parsed;
        try {
            parsed = jwtService.parseRefreshToken(rawRefreshToken);
        } catch (JwtValidationException ex) {
            return null;
        }
        if (parsed.role() != Role.ADMIN) {
            return null;
        }
        String tokenHash = TokenHasher.sha256Hex(rawRefreshToken);
        UserRefreshToken row = refreshTokenMapper.selectByHashForUpdate(tokenHash);
        LocalDateTime now = TimeUtils.now();
        if (row == null || row.getRevokedAt() != null
                || row.getExpiresAt() == null || !row.getExpiresAt().isAfter(now)
                || !Objects.equals(row.getUserId(), parsed.userId())) {
            return null;
        }
        User admin = userMapper.selectById(row.getUserId());
        if (admin == null || admin.getRole() != Role.ADMIN) {
            return null;
        }
        return admin.getId();
    }

    /**
     * 从管理员 Access Token 识别管理员：JWT 有效（type=access、role=ADMIN）、DB 角色仍为 ADMIN、tv 与 DB token_version 一致。
     */
    private Long resolveAdminIdFromAccess(String rawAccessToken) {
        if (rawAccessToken == null || rawAccessToken.isBlank()) {
            return null;
        }
        ParsedToken parsed;
        try {
            parsed = jwtService.parseAccessToken(rawAccessToken);
        } catch (JwtValidationException ex) {
            return null;
        }
        if (parsed.role() != Role.ADMIN) {
            return null;
        }
        User admin = userMapper.selectById(parsed.userId());
        if (admin == null || admin.getRole() != Role.ADMIN) {
            return null;
        }
        int currentVersion = admin.getTokenVersion() == null ? 0 : admin.getTokenVersion();
        if (parsed.tokenVersion() != currentVersion) {
            return null;
        }
        return admin.getId();
    }

    private String normalizeUsername(String raw) {
        if (raw == null) {
            return "";
        }
        // NFKC 折叠全角等兼容字符，再 strip + lowercase；重音仍由 DB utf8mb4_0900_ai_ci 归一（如 ádmin→admin）。
        return Normalizer.normalize(raw, Normalizer.Form.NFKC).strip().toLowerCase(Locale.ROOT);
    }

    private BusinessException refreshInvalid() {
        return new BusinessException(ErrorCode.REFRESH_TOKEN_INVALID,
                ErrorCode.REFRESH_TOKEN_INVALID.getDefaultMessage());
    }

    private BusinessException loginLocked(int retryAfterSeconds) {
        return new BusinessException(ErrorCode.ADMIN_LOGIN_LOCKED, ErrorCode.ADMIN_LOGIN_LOCKED.getDefaultMessage(),
                Map.of("retryAfterSeconds", Math.max(1, retryAfterSeconds)));
    }
}
