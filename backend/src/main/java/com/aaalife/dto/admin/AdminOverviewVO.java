package com.aaalife.dto.admin;

import com.fasterxml.jackson.annotation.JsonPropertyOrder;

import java.time.LocalDateTime;

/** 管理员总览（docs/13 §3.1）；所有计数均实时读 DB 全表。 */
@JsonPropertyOrder({
        "userTotal", "userRegular", "adminTotal", "newUsers7d",
        "mediaTotal", "imageTotal", "videoTotal", "mediaBytes",
        "publicTotal", "friendsTotal", "privateTotal",
        "friendPairTotal", "friendApplyTotal", "friendApplyPending", "serverTime"
})
public record AdminOverviewVO(
        long userTotal,
        long userRegular,
        long adminTotal,
        long newUsers7d,
        long mediaTotal,
        long imageTotal,
        long videoTotal,
        long mediaBytes,
        long publicTotal,
        long friendsTotal,
        long privateTotal,
        long friendPairTotal,
        long friendApplyTotal,
        long friendApplyPending,
        LocalDateTime serverTime
) {
}
