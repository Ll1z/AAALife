package com.aaalife.dto.media;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import lombok.Data;

/**
 * GET /api/users/{username}/media 查询参数（默认 type=ALL, sort=NEWEST, page=1, size=12）。
 */
@Data
public class MediaListQuery {

    @Pattern(regexp = "ALL|IMAGE|VIDEO", message = "type 只能是 ALL、IMAGE 或 VIDEO")
    private String type = "ALL";

    @Pattern(regexp = "NEWEST|OLDEST", message = "sort 只能是 NEWEST 或 OLDEST")
    private String sort = "NEWEST";

    @NotNull(message = "page 不能为空")
    @Min(value = 1, message = "page 必须大于等于 1")
    private Integer page = 1;

    @NotNull(message = "size 不能为空")
    @Min(value = 1, message = "size 必须为 1-50")
    @Max(value = 50, message = "size 必须为 1-50")
    private Integer size = 12;
}
