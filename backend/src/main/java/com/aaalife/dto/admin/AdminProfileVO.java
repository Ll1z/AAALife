package com.aaalife.dto.admin;

import com.aaalife.domain.Role;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;

/** 当前管理员资料（/api/admin/me 与 login/refresh 的 admin 字段）。 */
@JsonPropertyOrder({"id", "username", "nickname", "email", "avatarUrl", "role"})
public record AdminProfileVO(
        Long id,
        String username,
        String nickname,
        String email,
        String avatarUrl,
        Role role
) {
}
