package com.aaalife.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * media 表实体。storage_key 为相对 UPLOAD_DIR 的存储键：{userId}/{uuid}.{ext}，不对外暴露。
 */
@Data
@TableName("media")
public class Media {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long userId;

    private String title;

    private String description;

    private MediaKind mediaType;

    private String originalName;

    private String storageKey;

    private String mimeType;

    private Long fileSize;

    private Visibility visibility;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}
