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
 * 双 Token Cookie 读写：
 * - access_token : HttpOnly, SameSite=Lax, Path=/api,      Max-Age=Access TTL（供 img/video/download 原生请求）
 * - refresh_token: HttpOnly, SameSite=Lax, Path=/api/auth, Max-Age=Refresh TTL
 * - Secure 由 COOKIE_SECURE 配置。
 */
@Component
@RequiredArgsConstructor
public class AuthCookieService {

    public static final String ACCESS_COOKIE = "access_token";
    public static final String REFRESH_COOKIE = "refresh_token";
    public static final String ACCESS_COOKIE_PATH = "/api";
    public static final String REFRESH_COOKIE_PATH = "/api/auth";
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
