package com.aaalife.dto.admin;

import jakarta.validation.constraints.NotBlank;
import lombok.Data;

/** 管理员登录请求：{ "username": "...", "password": "..." }；两者 @NotBlank（缺失/空白 → 40001）。 */
@Data
public class AdminLoginRequest {

    @NotBlank(message = "用户名不能为空")
    private String username;

    @NotBlank(message = "密码不能为空")
    private String password;
}
