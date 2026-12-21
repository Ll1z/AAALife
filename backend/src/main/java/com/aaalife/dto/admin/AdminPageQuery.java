package com.aaalife.dto.admin;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import lombok.Getter;
import lombok.Setter;

/**
 * 管理员只读列表通用查询参数（docs/13 §3 General）：
 * page 默认 1（≥1），size 默认 20（1–100），keyword 可选（service 中 trim、空串视为不筛选、最长 100）。
 * 参数绑定/校验失败由全局异常处理统一映射为 40001 data.fieldErrors。
 */
@Getter
@Setter
public class AdminPageQuery {

    @NotNull(message = "page 不能为空")
    @Min(value = 1, message = "page 必须大于等于 1")
    private Integer page = 1;

    @NotNull(message = "size 不能为空")
    @Min(value = 1, message = "size 必须为 1-100")
    @Max(value = 100, message = "size 必须为 1-100")
    private Integer size = 20;

    private String keyword;

    /** 可选筛选值：空白（如前端“全部”传空串）视为未传；非空值 strip 后交给 @Pattern 校验。 */
    protected static String blankToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.strip();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
