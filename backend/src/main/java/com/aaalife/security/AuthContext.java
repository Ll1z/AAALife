package com.aaalife.security;

import com.aaalife.common.BusinessException;
import com.aaalife.common.ErrorCode;
import jakarta.servlet.http.HttpServletRequest;

/**
 * 当前请求登录态访问入口（由 JwtAuthenticationFilter 写入 request attribute）。
 */
public final class AuthContext {

    public static final String REQUEST_ATTRIBUTE = AuthContext.class.getName() + ".loginUser";

    private AuthContext() {
    }

    /** 可选登录态接口使用：游客返回 null。 */
    public static LoginUser getCurrentUser(HttpServletRequest request) {
        Object value = request.getAttribute(REQUEST_ATTRIBUTE);
        return value instanceof LoginUser user ? user : null;
    }

    /** 需要登录的接口使用：拦截器已保证登录，这里再做一次防御性检查。 */
    public static LoginUser requireUser(HttpServletRequest request) {
        LoginUser user = getCurrentUser(request);
        if (user == null) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED, "请先登录");
        }
        return user;
    }
}
