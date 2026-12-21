package com.aaalife.dto.user;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;

import java.time.LocalDateTime;

@JsonPropertyOrder({"id", "username", "nickname", "bio", "avatarUrl", "createdAt", "homepagePath",
        "isSelf", "isFriend"})
public record UserPublicVO(
        Long id,
        String username,
        String nickname,
        String bio,
        String avatarUrl,
        LocalDateTime createdAt,
        String homepagePath,
        @JsonProperty("isSelf") boolean isSelf,
        @JsonProperty("isFriend") boolean isFriend
) {
}
