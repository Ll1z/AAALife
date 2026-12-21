package com.aaalife.controller;

import com.aaalife.common.ApiResponse;
import com.aaalife.common.BusinessException;
import com.aaalife.dto.admin.AdminAuthResult;
import com.aaalife.dto.admin.AdminAuthSession;
import com.aaalife.dto.admin.AdminLoginRequest;
import com.aaalife.security.AuthCookieService;
import com.aaalife.security.ClientIpResolver;
import com.aaalife.security.PublicApi;
import com.aaalife.service.AdminAuthService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 第 3 期管理员认证接口（/api/admin/auth，docs/13 §2）。
 *
 * <p>三个端点均为 @PublicApi：JWT 过滤器对 /api/admin/auth/** 直接放行并忽略旧的 Access Token
 * （过期 Cookie 不阻塞重新登录/刷新/退出）。登录只写 admin_access_token / admin_refresh_token，
 * 绝不写普通用户 access_token / refresh_token；响应均 Cache-Control: no-store。</p>
 */
@RestController
@RequestMapping("/api/admin/auth")
@RequiredArgsConstructor
public class AdminAuthController {

    private final AdminAuthService adminAuthService;
    private final AuthCookieService cookieService;

    /** 管理员登录：{username,password}；错误统一 40120；失败 5 次后第 6 次起 42920（带 retryAfterSeconds/Retry-After）。 */
    @PublicApi
    @PostMapping("/login")
    public ApiResponse<AdminAuthResult> login(@Valid @RequestBody AdminLoginRequest request,
                                              HttpServletRequest httpRequest,
                                              HttpServletResponse response) {
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        String clientIp = ClientIpResolver.resolve(httpRequest.getRemoteAddr(), httpRequest.getHeader("X-Forwarded-For"));
        AdminAuthSession session = adminAuthService.login(request, clientIp);
        cookieService.writeAdminAuthCookies(response, session.accessToken(), session.refreshToken(),
                session.expiresIn());
        return ApiResponse.ok(session.toResult());
    }

    /** 管理员刷新：只读 admin_refresh_token Cookie；轮换；任何失败 40103 并清除管理员 Cookie。 */
    @PublicApi
    @PostMapping("/refresh")
    public ApiResponse<AdminAuthResult> refresh(HttpServletRequest request, HttpServletResponse response) {
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        AdminAuthSession session;
        try {
            session = adminAuthService.refresh(cookieService.readAdminRefreshCookie(request));
        } catch (BusinessException ex) {
            cookieService.clearAdminAuthCookies(response);
            throw ex;
        }
        cookieService.writeAdminAuthCookies(response, session.accessToken(), session.refreshToken(),
                session.expiresIn());
        return ApiResponse.ok(session.toResult());
    }

    /**
     * 管理员退出：公开幂等；总是清除管理员 Cookie。
     * 若携带有效管理员 Refresh Cookie，或有效管理员 Access Bearer/Cookie，则撤销该管理员全部 Refresh 并递增 token_version。
     */
    @PublicApi
    @PostMapping("/logout")
    public ApiResponse<Void> logout(HttpServletRequest request, HttpServletResponse response) {
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        try {
            adminAuthService.logout(
                    cookieService.readAdminRefreshCookie(request),
                    resolveBearer(request),
                    cookieService.readAdminAccessCookie(request));
        } finally {
            cookieService.clearAdminAuthCookies(response);
        }
        return ApiResponse.ok();
    }

    private static String resolveBearer(HttpServletRequest request) {
        String header = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (header == null || header.isBlank()) {
            return null;
        }
        String trimmed = header.strip();
        if (trimmed.length() > 7 && trimmed.regionMatches(true, 0, "Bearer ", 0, 7)) {
            return trimmed.substring(7).strip();
        }
        return null;
    }
}
