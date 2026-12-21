package com.aaalife.dto.friend;

import com.fasterxml.jackson.annotation.JsonPropertyOrder;

/** 好友申请/好友列表里的用户摘要（不含 email/role/存储路径）。username 保留注册时的字母大小写。 */
@JsonPropertyOrder({"id", "username", "nickname", "avatarUrl"})
public record FriendUserBriefVO(Long id, String username, String nickname, String avatarUrl) {
}
