package com.aaalife.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/** email_verification_code 表实体：6 位验证码仅保存 BCrypt 哈希。 */
@Data
@TableName("email_verification_code")
public class EmailVerificationCode {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String email;

    private EmailPurpose purpose;

    private String codeHash;

    private LocalDateTime expiresAt;

    private Integer attempts;

    /** 使用/作废时间；NULL 表示未使用。 */
    private LocalDateTime usedAt;

    private LocalDateTime createdAt;
}
