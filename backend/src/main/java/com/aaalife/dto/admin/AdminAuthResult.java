package com.aaalife.dto.admin;

import com.fasterxml.jackson.annotation.JsonPropertyOrder;

/** 管理员登录 / 刷新成功的 data（docs/13 §2.1 AdminAuthResult）。 */
@JsonPropertyOrder({"accessToken", "tokenType", "expiresIn", "admin"})
public record AdminAuthResult(
        String accessToken,
        String tokenType,
        long expiresIn,
        AdminProfileVO admin
) {
}
