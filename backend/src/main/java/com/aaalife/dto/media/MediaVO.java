package com.aaalife.dto.media;

import com.aaalife.domain.MediaKind;
import com.aaalife.domain.Visibility;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;

import java.time.LocalDateTime;

@JsonPropertyOrder({"id", "owner", "title", "description", "mediaType", "originalName", "mimeType",
        "fileSize", "visibility", "createdAt", "updatedAt", "streamUrl", "downloadUrl"})
public record MediaVO(
        Long id,
        MediaOwnerVO owner,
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
        String downloadUrl
) {
}
