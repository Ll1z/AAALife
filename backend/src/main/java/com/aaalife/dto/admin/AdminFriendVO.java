package com.aaalife.dto.admin;

import com.fasterxml.jackson.annotation.JsonPropertyOrder;

import java.time.LocalDateTime;

/**
 * 好友关系项（docs/13 §3.4）：每对只返回一条（user_id &lt; friend_id 的那行），
 * id = 该行 friend_relation.id，userA.id &lt; userB.id，createdAt 取该行 created_at。
 */
@JsonPropertyOrder({"id", "userA", "userB", "createdAt"})
public record AdminFriendVO(
        Long id,
        AdminUserBriefVO userA,
        AdminUserBriefVO userB,
        LocalDateTime createdAt
) {
}
