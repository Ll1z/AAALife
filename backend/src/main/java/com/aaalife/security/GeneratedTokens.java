package com.aaalife.security;

import java.time.LocalDateTime;

/** 一次签发的 Access + Refresh Token 以及 Refresh 入库所需的元数据。 */
public record GeneratedTokens(String accessToken, String refreshToken, long accessExpiresInSeconds,
                              LocalDateTime refreshExpiresAt, LocalDateTime issuedAt) {
}
