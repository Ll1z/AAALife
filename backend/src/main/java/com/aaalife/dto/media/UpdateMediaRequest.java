package com.aaalife.dto.media;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import lombok.Data;

/**
 * PATCH /api/media/{id}：三个字段全部必填（快速改权限也需发送完整三字段）。
 */
@Data
public class UpdateMediaRequest {

    @NotBlank(message = "标题不能为空")
    private String title;

    @NotNull(message = "描述不能为空（可为空字符串）")
    private String description;

    @NotBlank(message = "可见范围不能为空")
    @Pattern(regexp = "PUBLIC|FRIENDS|PRIVATE", message = "可见范围只能是 PUBLIC、FRIENDS 或 PRIVATE")
    private String visibility;
}
