package com.aaalife.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * friend_apply 表实体（第 2 期好友申请）。
 * 每次申请一行、历史保留；pending_slot 为数据库生成列（仅 PENDING=1），不映射、永不写入。
 */
@Data
@TableName("friend_apply")
public class FriendApply {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long fromUserId;

    private Long toUserId;

    private FriendApplyStatus status;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}
