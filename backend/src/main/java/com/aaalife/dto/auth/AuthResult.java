package com.aaalife.dto.auth;

import com.aaalife.dto.user.UserPrivateVO;

/**
 * 登录/注册/刷新的响应体（Refresh Token 只通过 HttpOnly Cookie 下发，绝不出现在响应体）。
 */
public record AuthResult(String accessToken, String tokenType, long expiresIn, UserPrivateVO user) {
}
