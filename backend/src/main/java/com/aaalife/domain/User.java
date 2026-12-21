package com.aaalife.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * user 表实体。注意：不映射生成列 admin_slot（由数据库维护，应用永不写入）。
 */
@Data
@TableName("user")
public class User {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String username;

    private String passwordHash;

    private String nickname;

    private String email;

    private LocalDateTime emailVerifiedAt;

    /** 头像相对存储路径：{userId}/avatars/{uuid}.{ext}，仅服务器内部使用。 */
    private String avatarPath;

    private String bio;

    private Role role;

    /** Access Token 版本号（M-02）：退出/改密/重置时原子 +1，旧 Access 立即失效；旧 token 无版本 claim 按 0 处理。 */
    private Integer tokenVersion;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}
