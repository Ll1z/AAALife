package com.aaalife.dto.admin;

import jakarta.validation.constraints.Pattern;
import lombok.Getter;
import lombok.Setter;

/** GET /api/admin/friend-applies 查询参数：status 可选 PENDING|ACCEPTED|REJECTED|CANCELLED；不传=全部。 */
@Getter
@Setter
public class AdminFriendApplyQuery extends AdminPageQuery {

    @Pattern(regexp = "PENDING|ACCEPTED|REJECTED|CANCELLED",
            message = "status 只能为 PENDING、ACCEPTED、REJECTED 或 CANCELLED")
    private String status;

    public void setStatus(String status) {
        this.status = blankToNull(status);
    }
}
