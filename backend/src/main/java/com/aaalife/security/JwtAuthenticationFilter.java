package com.aaalife.security;

import com.aaalife.common.ApiResponse;
import com.aaalife.common.ErrorCode;
import com.aaalife.domain.Role;
import com.aaalife.domain.User;
import com.aaalife.mapper.UserMapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * JWT 认证过滤器：
 *
 * <ol>
 *   <li>Access Token 读取顺序：普通接口 Authorization: Bearer 头 → access_token Cookie（Path=/api）；
 *       管理员接口 Authorization: Bearer 头 → admin_access_token Cookie（Path=/api/admin）。两套 Cookie 互不混用。</li>
 *   <li>无 Token：匿名放行，由 AuthInterceptor 决定是否 40100（@PublicApi 接口即游客）。</li>
 *   <li>有 Token 但过期/无效：即使目标是 @PublicApi 接口也直接返回 40101/40102，
 *       方便前端收到 401 后刷新再重试；/api/auth/** 与 /api/admin/auth/** 公开域不解析旧 Token。</li>
 *   <li>管理员 Token 只能访问 /api/admin/**；访问其他业务接口（含公开主页）返回 40300。</li>
 *   <li>普通用户 Token 访问 /api/admin/** 返回 40300；/api/admin/** 响应统一 Cache-Control: no-store。</li>
 * </ol>
 *
 * <p>不作为 @Component 自动注册，而是在 WebConfig 中通过 FilterRegistrationBean 单次注册，
 * 以保证顺序（CorsFilter 之后）。</p>
 */
@Slf4j
public class JwtAuthenticationFilter extends OncePerRequestFilter {

    private static final String CHANGE_PASSWORD_PATH = "/api/auth/password/change";
    private static final String ADMIN_PATH = "/api/admin";

    private final JwtService jwtService;
    private final UserMapper userMapper;
    private final ObjectMapper objectMapper;
    private final AuthCookieService cookieService;

    public JwtAuthenticationFilter(JwtService jwtService, UserMapper userMapper,
                                   ObjectMapper objectMapper, AuthCookieService cookieService) {
        this.jwtService = jwtService;
        this.userMapper = userMapper;
        this.objectMapper = objectMapper;
        this.cookieService = cookieService;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        String path = pathWithinApplication(request);
        boolean adminPath = isAdminPath(path);
        if (adminPath) {
            // docs/13：所有管理员接口响应（含认证/错误/stream/download）一律 no-store，禁止缓存
            response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        }
        if (!isApiPath(path) || "OPTIONS".equalsIgnoreCase(request.getMethod()) || isAuthExempt(path)) {
            filterChain.doFilter(request, response);
            return;
        }

        String token = adminPath ? resolveAdminAccessToken(request) : resolveAccessToken(request);
        if (token == null) {
            // 游客：交给 AuthInterceptor 判断接口是否 @PublicApi
            filterChain.doFilter(request, response);
            return;
        }

        try {
            ParsedToken parsed;
            try {
                parsed = jwtService.parseAccessToken(token);
            } catch (JwtValidationException ex) {
                ErrorCode code = ex.getReason() == JwtValidationException.Reason.EXPIRED
                        ? ErrorCode.ACCESS_TOKEN_EXPIRED : ErrorCode.ACCESS_TOKEN_INVALID;
                writeError(response, code, code.getDefaultMessage());
                return;
            }

            User user = userMapper.selectById(parsed.userId());
            if (user == null) {
                writeError(response, ErrorCode.ACCESS_TOKEN_INVALID, "登录凭证无效");
                return;
            }

            // M-02：Access JWT 的 tv 必须与数据库 user.token_version 一致（旧 token 无 claim 按 0 处理）。
            // 退出/改密/重置会递增 token_version，使该用户所有旧 Access 立即 40102；
            // 其他会话仍可用其有效 Refresh（不携带版本）换到最新版本 Access 恢复访问。
            int currentTokenVersion = user.getTokenVersion() == null ? 0 : user.getTokenVersion();
            if (parsed.tokenVersion() != currentTokenVersion) {
                writeError(response, ErrorCode.ACCESS_TOKEN_INVALID, "登录凭证已失效，请重新登录");
                return;
            }

            if (user.getRole() == Role.ADMIN && !adminPath) {
                writeError(response, ErrorCode.FORBIDDEN, "管理员账号不能访问普通用户接口");
                return;
            }
            if (user.getRole() != Role.ADMIN && adminPath) {
                writeError(response, ErrorCode.FORBIDDEN, "无权限访问该接口");
                return;
            }

            request.setAttribute(AuthContext.REQUEST_ATTRIBUTE,
                    new LoginUser(user.getId(), user.getUsername(), user.getRole()));
            filterChain.doFilter(request, response);
        } catch (Exception ex) {
            log.error("JWT 认证过滤器异常 path={}", path, ex);
            if (!response.isCommitted()) {
                writeError(response, ErrorCode.INTERNAL_ERROR, ErrorCode.INTERNAL_ERROR.getDefaultMessage());
            }
        }
    }

    /** 读取 Access Token：优先 Authorization: Bearer，其次 access_token Cookie。 */
    private String resolveAccessToken(HttpServletRequest request) {
        String header = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (header != null && !header.isBlank()) {
            String trimmed = header.trim();
            if (trimmed.length() > 7 && trimmed.regionMatches(true, 0, "Bearer ", 0, 7)) {
                return trimmed.substring(7).trim();
            }
            // 非 Bearer/空 Bearer：作为无效凭证处理（40102），不再回退 Cookie
            return trimmed;
        }
        return cookieService.readAccessCookie(request);
    }

    /**
     * 管理员路径读取 Access Token：优先 Authorization: Bearer，其次 admin_access_token Cookie。
     * 绝不读取普通用户 access_token Cookie（两套 Cookie Path 隔离 + 读取隔离）。
     */
    private String resolveAdminAccessToken(HttpServletRequest request) {
        String header = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (header != null && !header.isBlank()) {
            String trimmed = header.trim();
            if (trimmed.length() > 7 && trimmed.regionMatches(true, 0, "Bearer ", 0, 7)) {
                return trimmed.substring(7).trim();
            }
            // 非 Bearer/空 Bearer：作为无效凭证处理（40102），不再回退管理员 Cookie
            return trimmed;
        }
        return cookieService.readAdminAccessCookie(request);
    }

    private String pathWithinApplication(HttpServletRequest request) {
        String uri = request.getRequestURI();
        String contextPath = request.getContextPath();
        if (contextPath != null && !contextPath.isEmpty() && uri.startsWith(contextPath)) {
            return uri.substring(contextPath.length());
        }
        return uri;
    }

    private boolean isApiPath(String path) {
        return "/api".equals(path) || path.startsWith("/api/");
    }

    /**
     * /api/auth/** 为认证公开域：登录/注册/刷新/退出/发码/重置密码都忽略旧 Access Token。
     * 唯一例外是修改密码（需要登录）——必须正常校验 Access Token。
     * /api/admin/auth/** 为管理员认证公开域（登录/刷新/退出）：同样忽略旧 Access Token。
     */
    private boolean isAuthExempt(String path) {
        if (path.startsWith("/api/admin/auth/")) {
            return true;
        }
        return path.startsWith("/api/auth/") && !CHANGE_PASSWORD_PATH.equals(path);
    }

    private boolean isAdminPath(String path) {
        return ADMIN_PATH.equals(path) || path.startsWith(ADMIN_PATH + "/");
    }

    private void writeError(HttpServletResponse response, ErrorCode code, String message) throws IOException {
        if (response.isCommitted()) {
            return;
        }
        response.resetBuffer();
        response.setStatus(code.getHttpStatus());
        response.setContentType("application/json;charset=UTF-8");
        response.setCharacterEncoding("UTF-8");
        objectMapper.writeValue(response.getWriter(), ApiResponse.error(code, message, null));
        response.flushBuffer();
    }
}
