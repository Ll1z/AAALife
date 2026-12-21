package com.aaalife.domain;

/**
 * 好友申请状态（docs/10 §1 状态机）：
 * PENDING → ACCEPTED / REJECTED / CANCELLED；终态不可再改，历史保留。
 */
public enum FriendApplyStatus {
    PENDING,
    ACCEPTED,
    REJECTED,
    CANCELLED
}
