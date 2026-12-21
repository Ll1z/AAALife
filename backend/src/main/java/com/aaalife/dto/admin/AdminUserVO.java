package com.aaalife.dto.admin;

import com.aaalife.domain.Role;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;

import java.time.LocalDateTime;

/** 用户总览项（docs/13 §3.2）；包含管理员；不含 password_hash/token_version。 */
@JsonPropertyOrder({
        "id", "username", "nickname", "email", "role", "bio", "avatarUrl",
        "createdAt", "mediaCount", "friendCount"
})
public record AdminUserVO(
        Long id,
        String username,
        String nickname,
        String email,
        Role role,
        String bio,
        String avatarUrl,
        LocalDateTime createdAt,
        long mediaCount,
        long friendCount
) {
}
