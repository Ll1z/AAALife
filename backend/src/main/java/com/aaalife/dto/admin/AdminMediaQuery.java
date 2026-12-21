package com.aaalife.dto.admin;

import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import lombok.Getter;
import lombok.Setter;

/**
 * GET /api/admin/media 查询参数（docs/13 §3.3）：
 * userId 可选正整数；visibility ∈ PUBLIC|FRIENDS|PRIVATE；type ∈ IMAGE|VIDEO；
 * sort ∈ NEWEST（默认）|OLDEST；非法 → 40001。
 */
@Getter
@Setter
public class AdminMediaQuery extends AdminPageQuery {

    @Positive(message = "userId 必须为正整数")
    private Long userId;

    @Pattern(regexp = "PUBLIC|FRIENDS|PRIVATE", message = "visibility 只能为 PUBLIC、FRIENDS 或 PRIVATE")
    private String visibility;

    @Pattern(regexp = "IMAGE|VIDEO", message = "type 只能为 IMAGE 或 VIDEO")
    private String type;

    @Pattern(regexp = "NEWEST|OLDEST", message = "sort 只能为 NEWEST 或 OLDEST")
    private String sort = "NEWEST";

    public void setVisibility(String visibility) {
        this.visibility = blankToNull(visibility);
    }

    public void setType(String type) {
        this.type = blankToNull(type);
    }

    public void setSort(String sort) {
        // 未传时保留默认 NEWEST；显式传空串视同未传（默认 NEWEST）
        this.sort = blankToNull(sort);
    }
}
