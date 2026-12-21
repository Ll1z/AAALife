package com.aaalife.dto.friend;

import com.fasterxml.jackson.annotation.JsonPropertyOrder;

import java.time.LocalDateTime;

/** 好友列表项（GET /api/friends）：不含 email/role/存储路径。 */
@JsonPropertyOrder({"id", "username", "nickname", "avatarUrl", "bio", "becameFriendsAt"})
public record FriendVO(
        Long id,
        String username,
        String nickname,
        String avatarUrl,
        String bio,
        LocalDateTime becameFriendsAt
) {
}
