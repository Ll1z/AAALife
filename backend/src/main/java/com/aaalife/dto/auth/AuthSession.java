package com.aaalife.dto.auth;

import com.aaalife.dto.user.UserPrivateVO;

/**
 * 服务层内部登录结果：比 AuthResult 多 Refresh Token 明文，仅供 Controller 写入 HttpOnly Cookie。
 */
public record AuthSession(String accessToken, String refreshToken, long expiresIn, UserPrivateVO user) {

    public AuthResult toAuthResult() {
        return new AuthResult(accessToken, "Bearer", expiresIn, user);
    }
}
