package com.aaalife.controller;

import com.aaalife.common.ApiResponse;
import com.aaalife.dto.friend.FriendApplyVO;
import com.aaalife.dto.friend.FriendDeleteResponse;
import com.aaalife.dto.friend.FriendListVO;
import com.aaalife.dto.friend.FriendRequestsVO;
import com.aaalife.dto.friend.FriendStatusVO;
import com.aaalife.dto.friend.SendFriendRequest;
import com.aaalife.security.AuthContext;
import com.aaalife.security.LoginUser;
import com.aaalife.security.UserApi;
import com.aaalife.service.FriendService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 第 2 期好友体系接口（/api/friends，docs/10 §3）。
 * 全部为 @UserApi：仅普通用户登录可用（游客 40100；管理员 Token 在过滤器已 40300）；
 * 当前用户 ID 一律取自 JWT，绝不接受请求体/查询参数传入的“当前用户”。
 */
@RestController
@RequestMapping("/api/friends")
@RequiredArgsConstructor
public class FriendController {

    private final FriendService friendService;

    /** 好友列表（仅当前用户）：{items:[FriendVO], total}，按成为好友时间倒序。 */
    @UserApi
    @GetMapping
    public ApiResponse<FriendListVO> listFriends(HttpServletRequest request) {
        LoginUser current = AuthContext.requireUser(request);
        return ApiResponse.ok(friendService.listFriends(current));
    }

    /** 待处理好友申请：{incoming, outgoing}，仅 PENDING，按 created_at/id 倒序。 */
    @UserApi
    @GetMapping("/requests")
    public ApiResponse<FriendRequestsVO> listRequests(HttpServletRequest request) {
        LoginUser current = AuthContext.requireUser(request);
        return ApiResponse.ok(friendService.listPendingRequests(current));
    }

    /** 与某用户的关系状态：NONE / PENDING_OUTGOING / PENDING_INCOMING / FRIEND。 */
    @UserApi
    @GetMapping("/status/{userId}")
    public ApiResponse<FriendStatusVO> status(@PathVariable Long userId, HttpServletRequest request) {
        LoginUser current = AuthContext.requireUser(request);
        return ApiResponse.ok(friendService.getStatus(current, userId));
    }

    /**
     * 发送好友申请：{ "toUserId": 3 }。
     * @RequestBody(required=false) 让缺失请求体也由服务层统一映射为 40001 fieldErrors.toUserId（按 docs/10 §3.4）。
     */
    @UserApi
    @PostMapping("/requests")
    public ApiResponse<FriendApplyVO> sendRequest(@RequestBody(required = false) SendFriendRequest body,
                                                  HttpServletRequest request) {
        LoginUser current = AuthContext.requireUser(request);
        return ApiResponse.ok(friendService.sendRequest(current, body));
    }

    /** 同意好友申请（仅接收方）：条件更新 ACCEPTED + 同事务写双向 friend_relation。 */
    @UserApi
    @PostMapping("/requests/{id}/accept")
    public ApiResponse<FriendApplyVO> accept(@PathVariable Long id, HttpServletRequest request) {
        LoginUser current = AuthContext.requireUser(request);
        return ApiResponse.ok(friendService.acceptRequest(current, id));
    }

    /** 拒绝好友申请（仅接收方）：置 REJECTED，不建立关系。 */
    @UserApi
    @PostMapping("/requests/{id}/reject")
    public ApiResponse<FriendApplyVO> reject(@PathVariable Long id, HttpServletRequest request) {
        LoginUser current = AuthContext.requireUser(request);
        return ApiResponse.ok(friendService.rejectRequest(current, id));
    }

    /** 撤销好友申请（仅发送方）：置 CANCELLED，不建立关系。 */
    @UserApi
    @PostMapping("/requests/{id}/cancel")
    public ApiResponse<FriendApplyVO> cancel(@PathVariable Long id, HttpServletRequest request) {
        LoginUser current = AuthContext.requireUser(request);
        return ApiResponse.ok(friendService.cancelRequest(current, id));
    }

    /** 删除好友：任意一方；原子删除双向两行；不是好友/自己/不存在/管理员 → 40411；返回 {friendId}。 */
    @UserApi
    @DeleteMapping("/{userId}")
    public ApiResponse<FriendDeleteResponse> removeFriend(@PathVariable Long userId, HttpServletRequest request) {
        LoginUser current = AuthContext.requireUser(request);
        return ApiResponse.ok(friendService.removeFriend(current, userId));
    }
}
