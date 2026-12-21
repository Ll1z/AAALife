package com.aaalife.security;

import com.aaalife.config.AppProperties;
import com.aaalife.dto.auth.AuthSession;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * 双 Token Cookie 读写（普通用户 / 管理员两套 Cookie 完全隔离）：
 * - access_token : HttpOnly, SameSite=Lax, Path=/api,      Max-Age=Access TTL（供 img/video/download 原生请求）
 * - refresh_token: HttpOnly, SameSite=Lax, Path=/api/auth, Max-Age=Refresh TTL
 * - admin_access_token : HttpOnly, SameSite=Lax, Path=/api/admin,      Max-Age=Admin Access TTL
 * - admin_refresh_token: HttpOnly, SameSite=Lax, Path=/api/admin/auth, Max-Age=Refresh TTL
 * - Secure 由 COOKIE_SECURE 配置。
 */
@Component
@RequiredArgsConstructor
public class AuthCookieService {

    public static final String ACCESS_COOKIE = "access_token";
    public static final String REFRESH_COOKIE = "refresh_token";
    public static final String ACCESS_COOKIE_PATH = "/api";
    public static final String REFRESH_COOKIE_PATH = "/api/auth";
    public static final String ADMIN_ACCESS_COOKIE = "admin_access_token";
    public static final String ADMIN_REFRESH_COOKIE = "admin_refresh_token";
    public static final String ADMIN_ACCESS_COOKIE_PATH = "/api/admin";
    public static final String ADMIN_REFRESH_COOKIE_PATH = "/api/admin/auth";
    public static final String SAME_SITE = "Lax";

    private final AppProperties appProperties;

    public void writeAuthCookies(HttpServletResponse response, AuthSession session) {
        addCookie(response, ACCESS_COOKIE, session.accessToken(), ACCESS_COOKIE_PATH, session.expiresIn());
        addCookie(response, REFRESH_COOKIE, session.refreshToken(), REFRESH_COOKIE_PATH,
                appProperties.jwt().refreshTtlSeconds());
    }

    public void clearAuthCookies(HttpServletResponse response) {
        removeCookie(response, ACCESS_COOKIE, ACCESS_COOKIE_PATH);
        removeCookie(response, REFRESH_COOKIE, REFRESH_COOKIE_PATH);
    }

    public String readAccessCookie(HttpServletRequest request) {
        return readCookie(request, ACCESS_COOKIE);
    }

    public String readRefreshCookie(HttpServletRequest request) {
        return readCookie(request, REFRESH_COOKIE);
    }

    // ------------------------------------------------------------------ 管理员 Cookie（与普通用户 Cookie 互不混用、Path 隔离）

    /** 仅写 admin_access_token / admin_refresh_token；绝不触碰普通用户的 access_token / refresh_token。 */
    public void writeAdminAuthCookies(HttpServletResponse response, String accessToken, String refreshToken,
                                      long accessExpiresInSeconds) {
        addCookie(response, ADMIN_ACCESS_COOKIE, accessToken, ADMIN_ACCESS_COOKIE_PATH, accessExpiresInSeconds);
        addCookie(response, ADMIN_REFRESH_COOKIE, refreshToken, ADMIN_REFRESH_COOKIE_PATH,
                appProperties.jwt().refreshTtlSeconds());
    }

    /** 仅清除管理员 Cookie（登录失败/refresh 失败/logout），不影响普通用户登录态。 */
    public void clearAdminAuthCookies(HttpServletResponse response) {
        removeCookie(response, ADMIN_ACCESS_COOKIE, ADMIN_ACCESS_COOKIE_PATH);
        removeCookie(response, ADMIN_REFRESH_COOKIE, ADMIN_REFRESH_COOKIE_PATH);
    }

    public String readAdminAccessCookie(HttpServletRequest request) {
        return readCookie(request, ADMIN_ACCESS_COOKIE);
    }

    public String readAdminRefreshCookie(HttpServletRequest request) {
        return readCookie(request, ADMIN_REFRESH_COOKIE);
    }

    public String readCookie(HttpServletRequest request, String name) {
        Cookie[] cookies = request.getCookies();
        if (cookies == null) {
            return null;
        }
        for (Cookie cookie : cookies) {
            if (name.equals(cookie.getName())) {
                return cookie.getValue();
            }
        }
        return null;
    }

    private void addCookie(HttpServletResponse response, String name, String value, String path, long maxAgeSeconds) {
        ResponseCookie cookie = ResponseCookie.from(name, value)
                .httpOnly(true)
                .secure(appProperties.cookie().secure())
                .sameSite(SAME_SITE)
                .path(path)
                .maxAge(Duration.ofSeconds(maxAgeSeconds))
                .build();
        response.addHeader(HttpHeaders.SET_COOKIE, cookie.toString());
    }

    private void removeCookie(HttpServletResponse response, String name, String path) {
        ResponseCookie cookie = ResponseCookie.from(name, "")
                .httpOnly(true)
                .secure(appProperties.cookie().secure())
                .sameSite(SAME_SITE)
                .path(path)
                .maxAge(Duration.ZERO)
                .build();
        response.addHeader(HttpHeaders.SET_COOKIE, cookie.toString());
    }
}
