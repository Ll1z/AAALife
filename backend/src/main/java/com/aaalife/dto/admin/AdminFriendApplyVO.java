package com.aaalife.dto.admin;

import com.aaalife.domain.FriendApplyStatus;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;

import java.time.LocalDateTime;

/** 好友申请记录（全部历史状态；docs/13 §3.5）。 */
@JsonPropertyOrder({"id", "status", "fromUser", "toUser", "createdAt", "updatedAt"})
public record AdminFriendApplyVO(
        Long id,
        FriendApplyStatus status,
        AdminUserBriefVO fromUser,
        AdminUserBriefVO toUser,
        LocalDateTime createdAt,
        LocalDateTime updatedAt
) {
}
