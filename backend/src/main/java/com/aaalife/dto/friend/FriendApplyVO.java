package com.aaalife.dto.friend;

import com.aaalife.domain.FriendApplyStatus;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;

import java.time.LocalDateTime;

/** 好友申请 VO（发送/同意/拒绝/撤销 的响应，以及 PENDING 申请列表项）。 */
@JsonPropertyOrder({"id", "status", "fromUser", "toUser", "createdAt", "updatedAt"})
public record FriendApplyVO(
        Long id,
        FriendApplyStatus status,
        FriendUserBriefVO fromUser,
        FriendUserBriefVO toUser,
        LocalDateTime createdAt,
        LocalDateTime updatedAt
) {
}
