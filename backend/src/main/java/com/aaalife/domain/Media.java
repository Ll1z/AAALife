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

    /** 第 4 期：处理状态（DB 默认 READY 兼容旧数据）。 */
    private ProcessStatus processStatus;

    /** 上传时原始文件大小；压缩/转码完成后 file_size 为新大小，此字段保留原大小。 */
    private Long originalSize;

    private Integer width;

    private Integer height;

    private Long durationMs;

    /** 失败时的简短安全文案（≤255，不暴露 stderr/磁盘路径）；仅 AdminMediaVO 暴露。 */
    private String processError;

    private LocalDateTime processedAt;

    private LocalDateTime processStartedAt;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}
