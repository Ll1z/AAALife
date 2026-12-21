package com.aaalife.security;

import com.aaalife.common.TimeUtils;
import com.aaalife.config.AppProperties;
import com.aaalife.domain.Role;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.ExpiredJwtException;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Date;
import java.util.UUID;

/**
 * JWT 签发与校验：HS256；Access 30 分钟、Refresh 7 天（均可配）。
 *
 * <p>载荷：sub=用户ID、username、role、type(access/refresh)、jti、iat、exp。
 * 密钥直接使用 JWT_SECRET 的 UTF-8 字节（至少 32 字节），算法固定 HS256。</p>
 */
@Slf4j
@Service
public class JwtService {

    public static final String TYPE_ACCESS = "access";
    public static final String TYPE_REFRESH = "refresh";

    private final SecretKey key;
    private final long accessTtlSeconds;
    private final long refreshTtlSeconds;

    public JwtService(AppProperties appProperties) {
        String secret = appProperties.jwt().secret();
        if (secret == null || secret.isBlank()) {
            throw new IllegalStateException("JWT_SECRET 未配置：请检查仓库根目录 .env 或环境变量");
        }
        byte[] keyBytes = secret.getBytes(StandardCharsets.UTF_8);
        if (keyBytes.length < 32) {
            throw new IllegalStateException("JWT_SECRET 至少需要 32 字节（当前 " + keyBytes.length + " 字节）");
        }
        if (appProperties.jwt().accessTtlSeconds() <= 0 || appProperties.jwt().refreshTtlSeconds() <= 0) {
            throw new IllegalStateException("JWT_ACCESS_TTL_SECONDS 与 JWT_REFRESH_TTL_SECONDS 必须为正整数");
        }
        if (appProperties.jwt().refreshTtlSeconds() < appProperties.jwt().accessTtlSeconds()) {
            log.warn("JWT_REFRESH_TTL_SECONDS 小于 JWT_ACCESS_TTL_SECONDS，请检查 .env 配置");
        }
        // 显式指定 HmacSHA256，配合 HS256 使用；不要用 Keys.hmacShaKeyFor（长密钥会被它标成 HmacSHA512）
        this.key = new SecretKeySpec(keyBytes, "HmacSHA256");
        this.accessTtlSeconds = appProperties.jwt().accessTtlSeconds();
        this.refreshTtlSeconds = appProperties.jwt().refreshTtlSeconds();
    }

    public long getAccessTtlSeconds() {
        return accessTtlSeconds;
    }

    public long getRefreshTtlSeconds() {
        return refreshTtlSeconds;
    }

    /**
     * 签发 Access + Refresh。
     * Access JWT 写入 {@code tv}=当前 user.token_version（M-02）；Refresh JWT 不携带版本，
     * 这样其他会话在版本变化后仍可凭有效 Refresh 换到最新版本的 Access。
     */
    public GeneratedTokens generate(Long userId, String username, Role role, int tokenVersion) {
        LocalDateTime issuedAtLocal = TimeUtils.now();
        Instant issuedAt = issuedAtLocal.atZone(TimeUtils.ZONE).toInstant();
        String accessToken = build(userId, username, role, TYPE_ACCESS, issuedAt, accessTtlSeconds, tokenVersion);
        String refreshToken = build(userId, username, role, TYPE_REFRESH, issuedAt, refreshTtlSeconds, null);
        return new GeneratedTokens(accessToken, refreshToken, accessTtlSeconds,
                issuedAtLocal.plusSeconds(refreshTtlSeconds), issuedAtLocal);
    }

    private String build(Long userId, String username, Role role, String type, Instant issuedAt, long ttlSeconds,
                         Integer tokenVersion) {
        Instant expiresAt = issuedAt.plusSeconds(ttlSeconds);
        var builder = Jwts.builder()
                .subject(String.valueOf(userId))
                .claim("username", username)
                .claim("role", role.name())
                .claim("type", type)
                .id(UUID.randomUUID().toString());
        if (tokenVersion != null) {
            // 仅 Access Token 携带版本 claim（tv）；Refresh Token 不携带，便于跨会话在版本递增后恢复
            builder.claim("tv", tokenVersion);
        }
        return builder
                .issuedAt(Date.from(issuedAt))
                .expiration(Date.from(expiresAt))
                .signWith(key, Jwts.SIG.HS256)
                .compact();
    }

    /** 解析 Access Token；刷新 Token 冒充 Access 时按“无效”处理（40102）。 */
    public ParsedToken parseAccessToken(String token) {
        return parse(token, TYPE_ACCESS);
    }

    /** 解析 Refresh Token；Access Token 冒充 Refresh、类型不符都按无效处理（40103）。 */
    public ParsedToken parseRefreshToken(String token) {
        return parse(token, TYPE_REFRESH);
    }

    private ParsedToken parse(String token, String expectedType) {
        if (token == null || token.isBlank()) {
            throw new JwtValidationException(JwtValidationException.Reason.INVALID, "token 为空");
        }
        try {
            Claims claims = Jwts.parser()
                    .verifyWith(key)
                    .build()
                    .parseSignedClaims(token)
                    .getPayload();

            String type = claims.get("type", String.class);
            if (!expectedType.equals(type)) {
                throw new JwtValidationException(JwtValidationException.Reason.INVALID, "token 类型不匹配");
            }
            String subject = claims.getSubject();
            if (subject == null || !subject.matches("\\d{1,19}")) {
                throw new JwtValidationException(JwtValidationException.Reason.INVALID, "sub 不合法");
            }
            long userId;
            try {
                userId = Long.parseLong(subject);
            } catch (NumberFormatException ex) {
                throw new JwtValidationException(JwtValidationException.Reason.INVALID, "sub 不合法");
            }
            String roleName = claims.get("role", String.class);
            Role role;
            try {
                role = Role.valueOf(roleName);
            } catch (IllegalArgumentException | NullPointerException ex) {
                throw new JwtValidationException(JwtValidationException.Reason.INVALID, "role 不合法");
            }
            Date expiration = claims.getExpiration();
            if (expiration == null) {
                throw new JwtValidationException(JwtValidationException.Reason.INVALID, "缺少 exp");
            }
            String username = claims.get("username", String.class);
            // M-02：旧 Access Token 没有 tv claim 时按 0 处理；有则必须是 <= Integer.MAX_VALUE 的非负整数
            int tokenVersion = 0;
            Object tvClaim = claims.get("tv");
            if (tvClaim != null) {
                if (!(tvClaim instanceof Number tvNumber)) {
                    throw new JwtValidationException(JwtValidationException.Reason.INVALID, "tv 不合法");
                }
                long tv = tvNumber.longValue();
                if (tv < 0 || tv > Integer.MAX_VALUE || tvNumber.doubleValue() != (double) tv) {
                    throw new JwtValidationException(JwtValidationException.Reason.INVALID, "tv 不合法");
                }
                tokenVersion = (int) tv;
            }
            return new ParsedToken(userId, username, role, type, claims.getId(), expiration.toInstant(), tokenVersion);
        } catch (ExpiredJwtException ex) {
            throw new JwtValidationException(JwtValidationException.Reason.EXPIRED, "token 已过期");
        } catch (JwtValidationException ex) {
            throw ex;
        } catch (JwtException | IllegalArgumentException ex) {
            throw new JwtValidationException(JwtValidationException.Reason.INVALID, "token 无效");
        }
    }
}
