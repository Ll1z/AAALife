package com.aaalife.dto.friend;

import com.fasterxml.jackson.annotation.JsonPropertyOrder;

import java.util.List;

/** 好友申请列表（仅 PENDING）：incoming=收到的，outgoing=我发出的；均按 created_at DESC, id DESC。 */
@JsonPropertyOrder({"incoming", "outgoing"})
public record FriendRequestsVO(List<FriendApplyVO> incoming, List<FriendApplyVO> outgoing) {
}
