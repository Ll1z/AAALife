package com.aaalife.security;

import com.aaalife.domain.Role;

/**
 * 已通过 Access Token 鉴权的当前登录者（每次请求按 JWT sub 回查数据库，角色以数据库为准）。
 */
public record LoginUser(Long id, String username, Role role) {

    public boolean isAdmin() {
        return role == Role.ADMIN;
    }
}
