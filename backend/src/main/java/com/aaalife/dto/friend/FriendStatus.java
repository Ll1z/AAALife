package com.aaalife.dto.friend;

/** 当前登录用户与目标用户的好友关系状态（GET /api/friends/status/{userId}）。 */
public enum FriendStatus {
    NONE,
    PENDING_OUTGOING,
    PENDING_INCOMING,
    FRIEND
}
