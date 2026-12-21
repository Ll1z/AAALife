package com.aaalife.dto.admin;

import com.fasterxml.jackson.annotation.JsonPropertyOrder;

/** 管理员视图中的用户摘要（含 email；仅管理员只读接口返回；不含密码/版本/存储路径）。 */
@JsonPropertyOrder({"id", "username", "nickname", "email", "avatarUrl"})
public record AdminUserBriefVO(
        Long id,
        String username,
        String nickname,
        String email,
        String avatarUrl
) {
}
