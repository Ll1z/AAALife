package com.aaalife.dto.admin;

/**
 * 管理员认证会话（服务层内部 + Controller 写管理员 Cookie 用）：
 * refreshToken 只写入 HttpOnly admin_refresh_token Cookie，不进入 JSON 响应体。
 */
public record AdminAuthSession(
        String accessToken,
        String refreshToken,
        long expiresIn,
        AdminProfileVO admin
) {
    public AdminAuthResult toResult() {
        return new AdminAuthResult(accessToken, "Bearer", expiresIn, admin);
    }
}
