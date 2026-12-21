package com.aaalife.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * friend_relation 表实体（第 2 期写接口，第 1 期权限判断只读）。
 * 双向关系存两行；FRIENDS 可见性只认 (user_id=viewer, friend_id=owner)。
 */
@Data
@TableName("friend_relation")
public class FriendRelation {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long userId;

    private Long friendId;

    private LocalDateTime createdAt;
}
