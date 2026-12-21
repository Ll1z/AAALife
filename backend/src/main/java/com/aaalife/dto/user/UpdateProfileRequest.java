package com.aaalife.dto.user;

import lombok.Data;

/**
 * PATCH /api/users/me：仅 nickname / bio；其余字段（username/email/role/password）即便传入也会被忽略。
 */
@Data
public class UpdateProfileRequest {

    private String nickname;

    private String bio;
}
