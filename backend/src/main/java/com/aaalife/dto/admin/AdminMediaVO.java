package com.aaalife.dto.admin;

import com.aaalife.domain.MediaKind;
import com.aaalife.domain.ProcessStatus;
import com.aaalife.domain.Visibility;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;

import java.time.LocalDateTime;

/** 管理员素材视图（全部用户、全部可见性，含 PRIVATE；docs/13 §3.3）。 */
@JsonPropertyOrder({
        "id", "owner", "title", "description", "mediaType", "originalName", "mimeType",
        "fileSize", "visibility", "createdAt", "updatedAt", "streamUrl", "downloadUrl",
        "processStatus", "originalSize", "width", "height", "durationMs", "processedAt", "processError",
        "playbackSize", "coverUrl"
})
public record AdminMediaVO(
        Long id,
        AdminUserBriefVO owner,
        String title,
        String description,
        MediaKind mediaType,
        String originalName,
        String mimeType,
        long fileSize,
        Visibility visibility,
        LocalDateTime createdAt,
        LocalDateTime updatedAt,
        String streamUrl,
        String downloadUrl,
        ProcessStatus processStatus,
        Long originalSize,
        Integer width,
        Integer height,
        Long durationMs,
        LocalDateTime processedAt,
        String processError,
        Long playbackSize,
        String coverUrl
) {
}
