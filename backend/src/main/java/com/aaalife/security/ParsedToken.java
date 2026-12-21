package com.aaalife.security;

import com.aaalife.domain.Role;

import java.time.Instant;

/**
 * 通过签名与类型校验后的 JWT 载荷。
 * tokenVersion 来自 Access JWT 的 {@code tv} claim；旧 token 无该 claim 时按 0 处理（M-02）。
 */
public record ParsedToken(long userId, String username, Role role, String type, String jti, Instant expiresAt,
                          int tokenVersion) {
}
