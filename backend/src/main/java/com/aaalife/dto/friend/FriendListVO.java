package com.aaalife.dto.friend;

import com.fasterxml.jackson.annotation.JsonPropertyOrder;

import java.util.List;

/** 好友列表：{ items, total }；按 becameFriendsAt（friend_relation.created_at）倒序。 */
@JsonPropertyOrder({"items", "total"})
public record FriendListVO(List<FriendVO> items, long total) {
}
