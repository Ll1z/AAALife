package com.aaalife.dto.friend;

import com.fasterxml.jackson.annotation.JsonPropertyOrder;

import java.time.LocalDateTime;

/**
 * 好友关系状态：pendingRequestId 只在两个 PENDING 状态下非空；becameFriendsAt 只在 FRIEND 时非空。
 */
@JsonPropertyOrder({"status", "pendingRequestId", "becameFriendsAt"})
public record FriendStatusVO(FriendStatus status, Long pendingRequestId, LocalDateTime becameFriendsAt) {
}
