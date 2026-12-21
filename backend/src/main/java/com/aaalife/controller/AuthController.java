package com.aaalife.controller;

import com.aaalife.common.ApiResponse;
import com.aaalife.common.BusinessException;
import com.aaalife.dto.auth.AuthResult;
import com.aaalife.dto.auth.AuthSession;
import com.aaalife.dto.auth.ChangePasswordRequest;
import com.aaalife.dto.auth.EmailCodeRequest;
import com.aaalife.dto.auth.EmailCodeResponse;
import com.aaalife.dto.auth.LoginRequest;
import com.aaalife.dto.auth.RegisterRequest;
import com.aaalife.dto.auth.ResetPasswordRequest;
import com.aaalife.security.AuthContext;
import com.aaalife.security.AuthCookieService;
import com.aaalife.security.PublicApi;
import com.aaalife.security.UserApi;
import com.aaalife.service.AuthService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 认证接口（/api/auth）：双 Token + HttpOnly Cookie。
 * 公开端点不读取/不校验旧 Access Token；/password/change 需要普通用户登录。
 */
@RestController
@RequestMapping("/api/auth")
@RequiredArgsConstructor
public class AuthController {

    private final AuthService authService;
    private final AuthCookieService cookieService;

    @PublicApi
    @PostMapping("/email-code")
    public ApiResponse<EmailCodeResponse> sendEmailCode(@Valid @RequestBody EmailCodeRequest request) {
        return ApiResponse.ok(authService.requestEmailCode(request));
    }

    @PublicApi
    @PostMapping("/register")
    public ApiResponse<AuthResult> register(@Valid @RequestBody RegisterRequest request,
                                            HttpServletResponse response) {
        AuthSession session = authService.register(request);
        cookieService.writeAuthCookies(response, session);
        return ApiResponse.ok(session.toAuthResult());
    }

    @PublicApi
    @PostMapping("/login")
    public ApiResponse<AuthResult> login(@Valid @RequestBody LoginRequest request,
                                         HttpServletResponse response) {
        AuthSession session = authService.login(request);
        cookieService.writeAuthCookies(response, session);
        return ApiResponse.ok(session.toAuthResult());
    }

    /** 只从 HttpOnly refresh_token Cookie 读取；失败 40103 并清除两个 Cookie。 */
    @PublicApi
    @PostMapping("/refresh")
    public ApiResponse<AuthResult> refresh(HttpServletRequest request, HttpServletResponse response) {
        String rawRefreshToken = cookieService.readRefreshCookie(request);
        AuthSession session;
        try {
            session = authService.refresh(rawRefreshToken);
        } catch (BusinessException ex) {
            // Refresh Token 失效：清除登录 Cookie，便于前端回到游客态
            cookieService.clearAuthCookies(response);
            throw ex;
        }
        cookieService.writeAuthCookies(response, session);
        return ApiResponse.ok(session.toAuthResult());
    }

    /** 幂等退出：不要求 Access Token；无论 Refresh 是否有效都清除 Cookie。 */
    @PublicApi
    @PostMapping("/logout")
    public ApiResponse<Void> logout(HttpServletRequest request, HttpServletResponse response) {
        String rawRefreshToken = cookieService.readRefreshCookie(request);
        try {
            authService.logout(rawRefreshToken);
        } finally {
            cookieService.clearAuthCookies(response);
        }
        return ApiResponse.ok();
    }

    @UserApi
    @PostMapping("/password/change")
    public ApiResponse<Void> changePassword(@Valid @RequestBody ChangePasswordRequest request,
                                            HttpServletRequest httpRequest, HttpServletResponse response) {
        authService.changePassword(AuthContext.requireUser(httpRequest), request);
        // 撤销全部 Refresh Token 后清除 Cookie，要求重新登录
        cookieService.clearAuthCookies(response);
        return ApiResponse.ok();
    }

    @PublicApi
    @PostMapping("/password/reset")
    public ApiResponse<Void> resetPassword(@Valid @RequestBody ResetPasswordRequest request,
                                           HttpServletResponse response) {
        authService.resetPassword(request);
        cookieService.clearAuthCookies(response);
        return ApiResponse.ok();
    }
}
