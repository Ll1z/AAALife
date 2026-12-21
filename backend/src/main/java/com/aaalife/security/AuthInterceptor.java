package com.aaalife.security;

import com.aaalife.common.BusinessException;
import com.aaalife.common.ErrorCode;
import com.aaalife.domain.Role;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;

import java.lang.annotation.Annotation;

/**
 * 授权拦截器（在 JWT 过滤器解析出 LoginUser 之后）：
 * - @PublicApi：允许游客，可选登录态；
 * - 其余接口默认必须登录（缺失 → 40100）；
 * - 普通业务接口只允许 USER；管理员 Token 仅可访问 /api/admin/**（或 @AdminApi）；
 * - 普通用户 Token 不可访问管理员路径；
 * - /api/admin/auth/** 的 login/refresh/logout 标注 @PublicApi，其余 /api/admin/** 一律要求 @AdminApi/ADMIN；
 * - 所有 /api/admin/** 响应统一 Cache-Control: no-store（过滤器层已设置，这里为控制器/异常路径再兜底）。
 */
@Component
public class AuthInterceptor implements HandlerInterceptor {

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (!(handler instanceof HandlerMethod handlerMethod)) {
            return true;
        }
        String path = request.getRequestURI();
        if ("/api/admin".equals(path) || path.startsWith("/api/admin/")) {
            response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        }
        if (hasAnnotation(handlerMethod, PublicApi.class)) {
            return true;
        }

        LoginUser user = AuthContext.getCurrentUser(request);
        if (user == null) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED, "请先登录");
        }

        boolean adminOnly = hasAnnotation(handlerMethod, AdminApi.class)
                || "/api/admin".equals(path) || path.startsWith("/api/admin/");

        if (adminOnly) {
            if (user.role() != Role.ADMIN) {
                throw new BusinessException(ErrorCode.FORBIDDEN, "无权限访问该接口");
            }
            return true;
        }
        if (user.role() != Role.USER) {
            // 管理员 Token 不能访问任何普通用户业务接口（第 1 期无后台接口）
            throw new BusinessException(ErrorCode.FORBIDDEN, "管理员账号不能访问普通用户接口");
        }
        return true;
    }

    private boolean hasAnnotation(HandlerMethod handlerMethod, Class<? extends Annotation> annotationType) {
        return AnnotatedElementUtils.hasAnnotation(handlerMethod.getMethod(), annotationType)
                || AnnotatedElementUtils.hasAnnotation(handlerMethod.getBeanType(), annotationType);
    }
}
