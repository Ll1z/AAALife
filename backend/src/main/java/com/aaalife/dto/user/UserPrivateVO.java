package com.aaalife.dto.user;

import com.aaalife.domain.Role;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;

import java.time.LocalDateTime;

@JsonPropertyOrder({"id", "username", "nickname", "email", "bio", "avatarUrl", "role", "createdAt",
        "homepagePath"})
public record UserPrivateVO(
        Long id,
        String username,
        String nickname,
        String email,
        String bio,
        String avatarUrl,
        Role role,
        LocalDateTime createdAt,
        String homepagePath
) {
}
