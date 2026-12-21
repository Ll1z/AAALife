package com.aaalife.dto.auth;

public record EmailCodeResponse(long expiresInSeconds, long cooldownSeconds) {
}
