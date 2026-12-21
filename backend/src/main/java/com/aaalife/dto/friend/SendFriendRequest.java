package com.aaalife.dto.friend;

import com.fasterxml.jackson.databind.JsonNode;
import lombok.Data;

/**
 * POST /api/friends/requests 请求体：{ "toUserId": 3 }。
 *
 * <p>用 JsonNode 接收以便严格校验“非空整数”：字符串 "abc"、小数、布尔、对象、超出 long 范围等
 * 都在 FriendService#parseToUserId 统一映射为 40001 fieldErrors.toUserId（不静默截断/强转）。
 * 请求体里的 fromUserId 等多余字段不会生效（当前用户永远取自 JWT）。</p>
 */
@Data
public class SendFriendRequest {

    private JsonNode toUserId;
}
